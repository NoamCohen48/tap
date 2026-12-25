// The scrubber over the opened device's retained video.

import { useMemo, useRef, type PointerEvent as ReactPointerEvent } from "react";
import type { Action, Running, SessionMark } from "./activity";
import { duration } from "@parts/format";
import { tickLabel, ticks, type LogRow } from "./log";
import type { PerfStore } from "./perf";
import { LANE_PX, PerfLanes, TRACK_PX } from "./PerfLanes";
import { axisTicks, unheldSpans } from "./steps";
import type { FrameBuffer } from "./video";
import { Overview, useZoom, ZoomControls } from "./zoom";

type TrackProps = {
  buffer: FrameBuffer;
  version: number;
  // Live: the track spans the whole history and grows with it. Otherwise its scale is frozen
  // where live was left, so the head and markers stay where the user put them.
  live: boolean;
  position: number;
  actions: Action[];
  selected?: Action;
  /** The call in progress: a bar from its start to the live end. */
  running?: Running;
  /** Where sessions began and ended: the stretches nobody held the device are hatched. */
  marks: SessionMark[];
  clip?: { from: number; to: number };
  /** What a performance capture read during the selected action, under the scrubber. */
  measured: string;
  /** Set when the shown moment is not on the track: no playhead, and this text at its old end. */
  away?: string;
  log: LogRow[];
  logVersion: number;
  perf: PerfStore;
  perfVersion: number;
  onSeek: (index: number) => void;
  onSelect: (key: string) => void;
  onLogTick: (row: LogRow) => void;
};

/** The scrubber: time-proportional (a still screen sends no frames), with action markers, a
 * tick where the stream changed (a rotation or a capture restart) and, under the rail, the log's
 * markers, errors and gaps. */
export function Track({ buffer, version, live, position, actions, selected, running, marks, clip, measured, away, log, logVersion, perf, perfVersion, onSeek, onSelect, onLogTick }: TrackProps) {
  const track = useRef<HTMLDivElement>(null);
  const empty = buffer.empty;
  const frozen = useRef<{ startNs: bigint; endNs: bigint }>(undefined);
  if (live || empty) frozen.current = undefined;
  else {
    const headNs = buffer.timeline(Math.max(buffer.first, Math.min(position, buffer.end - 1)));
    // A moment newer than the frozen end was picked, or a replay ran past it: freeze again, over
    // all that is held by now, instead of crowding what came since against the end.
    if (!frozen.current || headNs > frozen.current.endNs) frozen.current = { startNs: buffer.timeline(buffer.first), endNs: buffer.timeline(buffer.end - 1) };
  }
  const startNs = empty ? 0n : (frozen.current?.startNs ?? buffer.timeline(buffer.first));
  const endNs = empty ? 0n : (frozen.current?.endNs ?? buffer.timeline(buffer.end - 1));
  const span = Number(endNs - startNs);
  const secondsOf = (ns: bigint) => Number(ns - startNs) / 1e9;
  const clampIndex = (index: number) => Math.max(buffer.first, Math.min(index, buffer.end - 1));
  // While live, a zoomed window keeps to the live end; paused, it stays where it is.
  const zoom = useZoom(track, span / 1e9, empty ? 0 : secondsOf(buffer.timeline(clampIndex(position))), live);
  // Fractions of the visible window: outside [0, 1] is off screen.
  const fractionAt = (ns: bigint) => zoom.fraction(secondsOf(ns));
  const at = (index: number) => (empty ? 0 : fractionAt(buffer.timeline(clampIndex(index))));
  const shown = (fraction: number) => fraction >= 0 && fraction <= 1;
  const clamp = (fraction: number) => Math.min(1, Math.max(0, fraction));

  // version: the retained range moved.
  const markers = useMemo(
    () =>
      actions.filter((action) => {
        if (!buffer.covers(action.event.clockId, action.event.startedMonotonicNs)) return false;
        const ns = buffer.timelineOf(action.event.clockId, action.event.startedMonotonicNs)!;
        return ns >= startNs && ns <= endNs;
      }),
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [actions, buffer, version, startNs, endNs],
  );
  const notable = useMemo(
    () =>
      log.filter((row) => {
        if (!row.notable || !buffer.covers(row.clockId, row.ns)) return false;
        const ns = buffer.timelineOf(row.clockId, row.ns)!;
        return ns >= startNs && ns <= endNs;
      }),
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [log, logVersion, buffer, version, startNs, endNs],
  );
  const changes = useMemo(
    () =>
      buffer.segments.flatMap((segment, index) => {
        if (index === 0 || segment.start < buffer.first || buffer.timeline(segment.start) > endNs) return [];
        const previous = buffer.segments[index - 1].header;
        const { width, height } = segment.header;
        const rotated = previous.width === height && previous.height === width;
        return [{ index: segment.start, label: rotated ? `Rotated to ${width > height ? "landscape" : "portrait"}` : `Video restarted (${width}×${height})` }];
      }),
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [buffer, version, endNs],
  );

  /** [from, to] track fractions of a stretch, cut to the window; undefined when outside it. */
  const spanAt = (fromNs: bigint | undefined, toNs: bigint | undefined): { left: string; width: string } | undefined => {
    if (empty || fromNs === undefined || toNs === undefined) return undefined;
    const from = fractionAt(fromNs);
    const to = fractionAt(toNs);
    if (to < 0 || from > 1) return undefined;
    return { left: `${clamp(from) * 100}%`, width: `${Math.max(0, clamp(to) - clamp(from)) * 100}%` };
  };
  const gaps = empty ? [] : unheldSpans(marks).flatMap(({ from, to }) => spanAt(buffer.timelineAtEpoch(from), to === undefined ? endNs : buffer.timelineAtEpoch(to)) ?? []);
  const ran = selected && spanAt(buffer.timelineOf(selected.event.clockId, selected.event.startedMonotonicNs), buffer.timelineOf(selected.event.clockId, selected.event.finishedMonotonicNs));
  const runs = live && running ? spanAt(buffer.timelineOf(running.call.clockId, running.call.startedMonotonicNs), endNs) : undefined;
  const axis = empty ? [] : axisTicks(zoom.shown.start, zoom.shown.end, secondsOf(buffer.timeline(buffer.end - 1)), 6);

  // eslint-disable-next-line react-hooks/exhaustive-deps
  const lanes = useMemo(() => perf.lanes(), [perf, perfVersion]);
  const seekTo = (event: ReactPointerEvent) => {
    const box = track.current?.getBoundingClientRect();
    if (!box || empty) return;
    const ratio = Math.min(1, Math.max(0, (event.clientX - box.left) / box.width));
    onSeek(buffer.indexAtTimeline(startNs + BigInt(Math.round(zoom.at(ratio) * 1e9))));
  };

  const secondsBack = empty ? 0 : Number(buffer.timeline(buffer.end - 1) - buffer.timeline(Math.min(position, buffer.end - 1))) / 1e9;
  const railStart = clamp(at(buffer.first));
  return (
    <div className={`scrubber${lanes.length && !empty ? " with-lanes" : ""}`}>
    <div
      ref={track}
      className={`track${zoom.zoomed ? " zoomed" : ""}`}
      style={lanes.length && !empty ? { height: TRACK_PX + lanes.length * LANE_PX } : undefined}
      role="slider"
      tabIndex={0}
      onKeyDown={(event) => {
        if (empty || (event.key !== "Home" && event.key !== "End")) return;
        event.preventDefault();
        onSeek(event.key === "Home" ? buffer.first : buffer.end - 1);
      }}
      aria-label="Position in the retained video"
      aria-valuemin={0}
      aria-valuemax={Math.round(span / 1e9)}
      aria-valuenow={empty ? 0 : Math.round(Number(buffer.timeline(Math.max(buffer.first, Math.min(position, buffer.end - 1))) - startNs) / 1e9)}
      aria-valuetext={secondsBack < 0.05 ? "Live" : `${duration(secondsBack)} behind live`}
      onPointerDown={(event) => {
        if ((event.target as HTMLElement).closest(".marker")) return;
        event.currentTarget.setPointerCapture(event.pointerId);
        seekTo(event);
      }}
      onPointerMove={(event) => {
        if (event.currentTarget.hasPointerCapture(event.pointerId)) seekTo(event);
      }}
    >
      {/* While frozen, history evicted from the start leaves the left of the rail empty. */}
      <div className="rail" style={{ left: `${railStart * 100}%` }} />
      {gaps.map((style) => (
        <div key={style.left} className="unheld" style={style} title="No connection held the device" />
      ))}
      {ran && <div className="ran" style={ran} />}
      {runs && <div className="runs" style={runs} />}
      {clip && <div className="clip-range" style={{ left: `${clamp(at(clip.from)) * 100}%`, width: `${Math.max(0, clamp(at(clip.to)) - clamp(at(clip.from))) * 100}%` }} />}
      {away === undefined && <div className="played" style={{ left: `${railStart * 100}%`, width: `${Math.max(0, clamp(at(position)) - railStart) * 100}%` }} />}
      {changes.filter((change) => shown(at(change.index))).map((change) => (
        <span key={change.index} className="stream-change" style={{ left: `${at(change.index) * 100}%` }} data-tip={change.label} aria-label={change.label} role="img" />
      ))}
      {markers.filter((action) => shown(fractionAt(buffer.timelineOf(action.event.clockId, action.event.startedMonotonicNs)!))).map((action) => (
        <button
          key={action.key}
          className={`marker${action.failed ? " failed" : ""}${action.key === selected?.key ? " selected" : ""}`}
          style={{ left: `${fractionAt(buffer.timelineOf(action.event.clockId, action.event.startedMonotonicNs)!) * 100}%` }}
          data-tip={action.summary}
          aria-label={action.summary}
          tabIndex={-1}
          onClick={() => onSelect(action.key)}
        />
      ))}
      {ticks(notable, (row) => fractionAt(buffer.timelineOf(row.clockId, row.ns)!)).map((tick) => (
        <button
          key={String(tick.row.seq)}
          className={`marker log-tick${tick.row.bad ? " bad" : ""}`}
          style={{ left: `${tick.at * 100}%` }}
          data-tip={tickLabel(tick)}
          aria-label={tickLabel(tick)}
          tabIndex={-1}
          onClick={() => {
            onSeek(buffer.indexAtTimeline(buffer.timelineOf(tick.row.clockId, tick.row.ns)!));
            onLogTick(tick.row);
          }}
        />
      ))}
      {away === undefined && shown(at(position)) && <div className="head" style={{ left: `${at(position) * 100}%` }} />}
      {away && <span className="away">{away}</span>}
      <Overview zoom={zoom} />
      {lanes.length > 0 && !empty && (
        <PerfLanes
          lanes={lanes}
          fraction={(point) => {
            const ns = buffer.timelineOf(point.clockId, point.ns);
            return ns === undefined ? -1 : fractionAt(ns);
          }}
          version={`${perfVersion}:${version}:${startNs}:${endNs}:${zoom.shown.start}:${zoom.shown.end}`}
          head={away === undefined ? at(position) : -1}
          track={track}
        />
      )}
    </div>
    <div className="axis" aria-hidden="true">
      {axis.map((tick) => (
        <span key={tick.label} style={{ left: `${zoom.fraction(tick.at) * 100}%` }}>
          {tick.label}
        </span>
      ))}
    </div>
    <ZoomControls zoom={zoom} />
    {measured && (
      <p className="note measured" title="What the test's performance capture read between the action's call and its reply">
        During the action: {measured}
      </p>
    )}
    </div>
  );
}
