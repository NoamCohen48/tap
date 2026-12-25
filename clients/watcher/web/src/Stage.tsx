// The opened device: its screen (live, paused or replayed), the pictures before and after an action,
// or the storyboard; over the scrubber, clips and recordings.

import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode, type RefObject } from "react";
import { ActionHead, BeforeAfter, ratioStyle, Storyboard } from "./ActionPictures";
import type { Action, Running, SessionMark } from "./activity";
import { api, errorText } from "./api";
import { summary } from "@parts/describe";
import { bytes, clock, duration } from "@parts/format";
import type { ActiveRecording, Recording } from "./gen/watcher_pb";
import type { Lost } from "./DeviceView";
import { during } from "./perf";
import { BoundsOverlay, hierarchyAt, useHierarchy } from "./hierarchy";
import type { DeviceFeed } from "./hooks";
import * as Icon from "./icons";
import type { LogRow } from "./log";
import { onTabListKey } from "./tabs";
import { TapOverlay } from "./tapOverlay";
import { Track } from "./Track";
import { Player, type FrameBuffer } from "./video";

type Mode = { kind: "live" } | { kind: "paused"; index: number } | { kind: "playing"; index: number };

/** What the stage shows: the video, one action's pictures, or all of them in order. */
export type StageView = "screen" | "pair" | "story";
const VIEWS: [StageView, string][] = [
  ["screen", "Screen"],
  ["pair", "Before & after"],
  ["story", "Storyboard"],
];
const SECOND_NS = 1_000_000_000n;
const CLIP_DEFAULT_NS = 10n * SECOND_NS;
/** A clip of an action: what led to it, and how it left the screen. */
const CLIP_LEAD_NS = 5n * SECOND_NS;
const CLIP_TRAIL_NS = SECOND_NS;
/** A replay of an action starts and ends this far from it. */
const REPLAY_MARGIN_NS = SECOND_NS;
/** The first decoded frame takes a moment; the last one stays up for it. */
const REPLAY_TAIL_MS = 300;

/** A moment on a daemon's monotonic clock. */
export type Moment = { clockId: string; ns: bigint };
/** Show the screen at a moment; a new `id` asks again for the same one. */
/** With [optional], nothing is said when the video of that moment is gone. */
export type SeekRequest = Moment & { id: number; optional?: boolean };

type Props = {
  serial: string;
  attachment?: string;
  feed: DeviceFeed;
  /** Called with the buffer after every new frame, outside React; the stage puts its player here. */
  frames: RefObject<(buffer: FrameBuffer) => void>;
  maxSeconds: number;
  /** Why the device has no screen at all (offline, unauthorized). */
  unavailable?: string;
  view: StageView;
  onView: (view: StageView) => void;
  actions: Action[];
  selected?: Action;
  running?: Running;
  marks: SessionMark[];
  onSelect: (key: string | undefined) => void;
  /** The next or previous action of the list. */
  onStep: (dir: 1 | -1) => void;
  recording?: ActiveRecording;
  onRecordingChanged: () => void;
  onSaved: (recording: Recording) => void;
  notify: (message: string, failed?: boolean) => void;
  seekRequest?: SeekRequest;
  /** Where the video is while it is not live: the shown frame's host receipt. */
  onPlayhead: (moment: Moment | undefined) => void;
  onLogTick: (row: LogRow) => void;
  lost?: Lost;
  /** Copies the failed action as text. */
  onCopy: () => void;
  /** Beside a failed action's pictures: why it failed. */
  failure?: ReactNode;
};

export function Stage({ serial, attachment, feed, frames, maxSeconds, unavailable, view, onView, actions, selected, running, marks, onSelect, onStep, recording, onRecordingChanged, onSaved, notify, seekRequest, onPlayhead, onLogTick, lost, onCopy, failure }: Props) {
  const canvas = useRef<HTMLCanvasElement>(null);
  const tapCanvas = useRef<HTMLCanvasElement>(null);
  const tapOverlay = useRef<TapOverlay>(undefined);
  const player = useRef<Player>(undefined);
  const [mode, setModeState] = useState<Mode>({ kind: "live" });
  const modeRef = useRef(mode);
  const [clip, setClip] = useState<{ from: number; to: number; around?: string }>();
  /** The action whose video plays in place of its pictures. */
  const [replaying, setReplaying] = useState(false);
  const replayTimer = useRef<ReturnType<typeof setTimeout>>(undefined);
  const [busy, setBusy] = useState(false);
  const [inspectBounds, setInspectBounds] = useState(false);
  const hierarchy = useHierarchy(inspectBounds && view === "screen" ? attachment : undefined);
  const [decodeError, setDecodeError] = useState("");

  const setMode = useCallback((next: Mode) => {
    modeRef.current = next;
    setModeState(next);
  }, []);

  // Positions are absolute indices, so a new stream (a rotation) keeps a pause, a replay and a
  // clip where they are; only the live player follows it. Behind the pictures nothing decodes.
  const buffer = feed.buffer;
  const versions = feed.versions;
  const viewRef = useRef(view);
  viewRef.current = view;
  const follow = useCallback(() => {
    if (modeRef.current.kind !== "live" || viewRef.current !== "screen") return;
    try {
      player.current?.live(buffer);
    } catch (error) {
      setDecodeError(errorText(error));
    }
  }, [buffer]);
  useEffect(() => {
    frames.current = follow;
    return () => {
      frames.current = () => undefined;
    };
  }, [frames, follow]);

  useEffect(() => {
    if (!canvas.current || !tapCanvas.current) return;
    tapOverlay.current = new TapOverlay(tapCanvas.current);
    player.current = new Player(canvas.current, setDecodeError, (frames, us, width, height) =>
      tapOverlay.current?.frame(frames, us, width, height, modeRef.current.kind === "live"),
    );
    return () => {
      player.current?.stop();
      tapOverlay.current?.reset();
    };
  }, []);

  useEffect(() => {
    tapOverlay.current?.update(actions, modeRef.current.kind === "live");
  }, [actions]);

  // Seeks are coalesced: a drag asks for many, the decoder shows the latest.
  const seeking = useRef<{ running: boolean; pending?: number }>({ running: false });
  const seek = useCallback(
    async (index: number) => {
      const state = seeking.current;
      state.pending = index;
      if (state.running) return;
      state.running = true;
      try {
        while (state.pending !== undefined) {
          const target = state.pending;
          state.pending = undefined;
          await player.current?.seek(buffer, Math.max(buffer.first, Math.min(target, buffer.end - 1)));
        }
      } catch (error) {
        setDecodeError(errorText(error));
      } finally {
        state.running = false;
      }
    },
    [buffer],
  );

  const pause = useCallback(
    (index: number) => {
      if (buffer.empty) return;
      const clamped = Math.max(buffer.first, Math.min(index, buffer.end - 1));
      setMode({ kind: "paused", index: clamped });
      void seek(clamped);
    },
    [buffer, seek, setMode],
  );

  const goLive = useCallback(() => {
    player.current?.stop();
    setMode({ kind: "live" });
    try {
      player.current?.live(buffer);
    } catch (error) {
      setDecodeError(errorText(error));
    }
  }, [buffer, setMode]);

  const lastTick = useRef(0);
  const play = useCallback(
    (from: number) => {
      if (buffer.empty) return;
      const start = from >= buffer.end - 1 ? buffer.first : Math.max(from, buffer.first);
      setMode({ kind: "playing", index: start });
      try {
        player.current?.play(
          buffer,
          start,
          (mediaUs) => {
            const now = performance.now();
            if (now - lastTick.current < 250) return;
            lastTick.current = now;
            setMode({ kind: "playing", index: buffer.indexAtMedia(mediaUs) });
          },
          goLive,
          (us) => tapOverlay.current?.replay(buffer, us),
        );
      } catch (error) {
        setDecodeError(errorText(error));
      }
    },
    [buffer, goLive, setMode],
  );

  /** Back from a replay to the pictures. */
  const stopReplay = useCallback(() => {
    clearTimeout(replayTimer.current);
    replayTimer.current = undefined;
    setReplaying(false);
    player.current?.stop();
    setMode({ kind: "live" });
  }, [setMode]);
  useEffect(() => () => clearTimeout(replayTimer.current), []);

  // Where the selected action starts and ends in the video, while it is kept.
  const startIndex = useMemo(() => {
    const event = selected?.event;
    if (!event || !buffer.covers(event.clockId, event.startedMonotonicNs)) return undefined;
    return buffer.indexAtTimeline(buffer.timelineOf(event.clockId, event.startedMonotonicNs)!);
    // versions.video: the buffer changed under the same objects.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [selected, buffer, versions.video]);
  const endNs = selected && startIndex !== undefined ? buffer.timelineOf(selected.event.clockId, selected.event.finishedMonotonicNs ?? selected.event.startedMonotonicNs)! : undefined;

  // Behind the pictures the playhead stands at their action. Its video may be gone, or not here yet.
  const pictured = view === "pair" && selected !== undefined && !replaying;
  const parked = pictured && startIndex !== undefined;
  const away = pictured && !parked && !buffer.empty;
  const position = parked ? startIndex : mode.kind === "live" ? buffer.end - 1 : Math.max(buffer.first, Math.min(mode.index, buffer.end - 1));
  /** What the transport acts on: a parked playhead is a pause at the action. */
  const replayRef = useRef(replaying);
  replayRef.current = replaying;
  const place = useRef<Mode>(mode);
  place.current = parked ? { kind: "paused", index: position } : mode;
  const current = buffer.empty ? undefined : buffer.at(position);
  const header = current ? buffer.headerAt(position) : undefined;
  const bounds = header && hierarchy && (mode.kind !== "live" || !hierarchy.error)
    ? hierarchyAt(hierarchy.samples, header, mode.kind === "live" ? undefined : current?.receivedMonotonicNs)
    : undefined;

  // On the screen view, selecting an action moves the video to its start, once per selection
  // (frames arriving later must not pull the user back after they moved on).
  const jumped = useRef<string>(undefined);
  useEffect(() => {
    if (view !== "screen") {
      jumped.current = undefined;
      if (replayRef.current) stopReplay();
      else if (modeRef.current.kind !== "paused") {
        player.current?.stop();
        if (modeRef.current.kind === "playing") setMode({ kind: "live" });
      }
      return;
    }
    if (!selected || startIndex === undefined) {
      if (!selected) jumped.current = undefined;
      follow();
      return;
    }
    if (jumped.current === selected.key) return;
    jumped.current = selected.key;
    pause(startIndex);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [view, selected?.key, startIndex === undefined]);

  /** Moving through the video shows it. The selection stays; it does not pull the video back. */
  const browse = useCallback(() => {
    clearTimeout(replayTimer.current);
    setReplaying(false);
    if (viewRef.current === "screen") return;
    jumped.current = selected?.key;
    viewRef.current = "screen";
    onView("screen");
  }, [onView, selected]);

  /** Plays the selected action's video where its pictures are, then shows the pictures again. */
  const replay = useCallback(() => {
    if (startIndex === undefined || endNs === undefined || buffer.empty) return;
    const from = buffer.indexAtTimeline(buffer.timeline(startIndex) - REPLAY_MARGIN_NS);
    const until = endNs + REPLAY_MARGIN_NS;
    const last = buffer.indexAtTimeline(until);
    clearTimeout(replayTimer.current);
    setReplaying(true);
    setMode({ kind: "playing", index: from });
    try {
      player.current?.play(
        buffer,
        from,
        (mediaUs) => {
          if (performance.now() - lastTick.current < 100) return;
          lastTick.current = performance.now();
          setMode({ kind: "playing", index: buffer.indexAtMedia(mediaUs) });
        },
        // The newest frame stays up until the time is over: a still screen sends no more.
        () => undefined,
        (us) => tapOverlay.current?.replay(buffer, us),
      );
    } catch (error) {
      setDecodeError(errorText(error));
    }
    const ms = (buffer.mediaUs(last) - buffer.mediaUs(from)) / 1000 + Number(until - buffer.timeline(last)) / 1e6;
    replayTimer.current = setTimeout(stopReplay, ms + REPLAY_TAIL_MS);
  }, [buffer, endNs, setMode, startIndex, stopReplay]);

  // A log entry was picked: show the last frame received at or before it.
  useEffect(() => {
    if (!seekRequest) return;
    if (!buffer.covers(seekRequest.clockId, seekRequest.ns)) {
      const newest = buffer.newest();
      const ahead = newest && buffer.headerAt(buffer.end - 1).clockId === seekRequest.clockId && seekRequest.ns > newest.receivedMonotonicNs;
      if (ahead) {
        // Logged after the newest frame (a still screen sends none): that frame is the screen.
        browse();
        pause(buffer.end - 1);
      } else if (!seekRequest.optional) {
        notify(goneText(maxSeconds), true);
      }
      return;
    }
    browse();
    pause(buffer.indexAtTimeline(buffer.timelineOf(seekRequest.clockId, seekRequest.ns)!));
    // Once per request: later frames must not pull the view back.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [seekRequest?.id]);

  const live = mode.kind === "live" && !pictured;
  // Behind the pictures the log follows the action itself, also when its video is gone.
  const headClock = pictured ? selected.event.clockId : current && !live ? buffer.headerAt(position).clockId : undefined;
  const headNs = pictured ? selected.event.startedMonotonicNs : current && !live ? current.receivedMonotonicNs : undefined;
  useEffect(() => {
    onPlayhead(headClock !== undefined && headNs !== undefined ? { clockId: headClock, ns: headNs } : undefined);
  }, [headClock, headNs, onPlayhead]);

  // Keyboard: space, ←/→, L, Esc (clip mode). j/k and Esc for the selection live in the timeline.
  useEffect(() => {
    const onKey = (event: KeyboardEvent) => {
      if (event.target instanceof HTMLElement && event.target.closest("input, textarea, select")) return;
      if (event.metaKey || event.ctrlKey || event.altKey || buffer.empty) return;
      const current = place.current;
      const at = current.kind === "live" ? buffer.end - 1 : current.index;
      if (event.key === " ") {
        if (event.target instanceof HTMLElement && event.target.closest("button, summary, a")) return;
        event.preventDefault();
        browse();
        if (current.kind === "playing") pause(at);
        else if (current.kind === "paused") play(at);
        else pause(at);
      } else if (event.key === "ArrowLeft" || event.key === "ArrowRight") {
        event.preventDefault();
        browse();
        pause(at + (event.key === "ArrowLeft" ? -1 : 1) * (event.shiftKey ? 15 : 1));
      } else if (event.key === "l" || event.key === "L") {
        browse();
        goLive();
      } else if (event.key === "r" || event.key === "R") {
        if (replayRef.current) stopReplay();
        else if (viewRef.current === "pair") replay();
      } else if (event.key === "Escape" && clip) {
        setClip(undefined);
      }
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [browse, buffer, clip, goLive, pause, play, replay, stopReplay]);

  const startClip = () => {
    if (buffer.empty) return;
    if (selected && startIndex !== undefined && endNs !== undefined && (view === "pair" || (!live && position >= startIndex && buffer.timeline(position) <= endNs + CLIP_TRAIL_NS))) {
      setClip({ from: buffer.indexAtTimeline(buffer.timeline(startIndex) - CLIP_LEAD_NS), to: buffer.indexAtTimeline(endNs + CLIP_TRAIL_NS), around: summary({ ...selected.described, outcome: "" }) });
      return;
    }
    browse();
    const to = position;
    const from = buffer.indexAtTimeline(buffer.timeline(to) - CLIP_DEFAULT_NS);
    setClip({ from, to });
    if (mode.kind !== "paused") pause(to);
  };

  const saveClip = async () => {
    if (!clip || buffer.empty) return;
    const from = Math.max(clip.from, buffer.first);
    const to = Math.min(clip.to, buffer.end - 1);
    if (from > to) return notify("The clip's frames are no longer retained", true);
    setBusy(true);
    try {
      const response = await api.saveClip({
        serial,
        fromStreamId: buffer.headerAt(from).streamId,
        fromSeq: buffer.at(from).seq,
        toStreamId: buffer.headerAt(to).streamId,
        toSeq: buffer.at(to).seq,
      });
      setClip(undefined);
      if (response.recording) onSaved(response.recording);
    } catch (error) {
      notify(`Could not save the clip: ${errorText(error)}`, true);
    } finally {
      setBusy(false);
    }
  };

  const toggleRecording = async () => {
    setBusy(true);
    try {
      if (recording) {
        const response = await api.stopRecording({ serial });
        if (response.recording) onSaved(response.recording);
      } else {
        await api.startRecording({ serial });
      }
      onRecordingChanged();
    } catch (error) {
      notify(errorText(error), true);
      onRecordingChanged();
    } finally {
      setBusy(false);
    }
  };

  const empty = buffer.empty;
  const paused = parked || mode.kind === "paused";
  // Not live: the back end is out of reach, or the device's video stopped.
  const stale = Boolean(lost) || feed.video.state === "unavailable";
  const measured = useMemo(() => {
    const event = selected?.event;
    if (!event || event.startedMonotonicNs === undefined) return "";
    return during(feed.perf, event.clockId, event.startedMonotonicNs, event.finishedMonotonicNs ?? event.startedMonotonicNs);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [selected, feed.perf, versions.perf]);
  const notYet = Boolean(selected && !empty && pending(buffer, selected));
  const behindS = current ? Number(buffer.timeline(buffer.end - 1) - buffer.timeline(position)) / 1e9 : 0;
  const placeholder = unavailable
    ? { title: "No screen", text: unavailable }
    : feed.video.state === "unavailable" && empty
      ? { title: "No video", text: `${feed.video.error}. The watcher keeps trying.` }
      : empty
        ? { title: "", text: feed.video.state === "connecting" ? "Connecting to the screen" : "Waiting for the first frame" }
        : undefined;
  return (
    <section className="stage" aria-label="Device screen">
      <div className="stage-bar">
        <div className="segmented" role="tablist" aria-label="Show" onKeyDown={onTabListKey}>
          {VIEWS.map(([value, label]) => (
            <button key={value} role="tab" id={`view-${value}`} aria-controls="stage-view" aria-selected={view === value} tabIndex={view === value ? 0 : -1} onClick={() => onView(value)}>
              {label}
            </button>
          ))}
        </div>
        <span className="spacer" />
        {view === "screen" && (
          <button
            className="button quiet"
            aria-pressed={inspectBounds}
            disabled={!attachment && !inspectBounds}
            onClick={() => setInspectBounds((on) => !on)}
            title={attachment || inspectBounds ? "Outline the elements the tests can see" : "Outline the elements the tests can see (needs a connection holding the device)"}
            aria-label="Bounds"
          >
            <Icon.Bounds /> <span className="label">Bounds</span>
          </button>
        )}
        <button className="button quiet" disabled={empty || (lost?.watcher && !clip)} aria-pressed={Boolean(clip)} onClick={() => (clip ? setClip(undefined) : startClip())} title={selected && startIndex !== undefined ? "Save the video around this action" : "Save part of the retained video"} aria-label="Clip">
          <Icon.Scissors /> <span className="label">Clip</span>
        </button>
        <button
          className={`button${recording ? " recording" : ""}`}
          disabled={busy || Boolean(lost) || (feed.video.state !== "streaming" && !recording)}
          onClick={toggleRecording}
          title={recording ? "Stop and save the recording" : "Record the device until you stop"}
          aria-label={recording ? "Stop recording" : "Record"}
        >
          {recording ? <span className="dot pulse" /> : <Icon.Record />}
          <span className="label">{recording ? `Stop ${duration(recording.seconds)}, ${bytes(recording.bytes)}` : "Record"}</span>
        </button>
      </div>
      <div className={`stage-view${failure && view === "pair" ? " failed" : ""}`} id="stage-view" role="tabpanel" aria-labelledby={`view-${view}`}>
        {view === "pair" && selected && (
          <ActionHead action={selected} pictures={feed.pictures.get(selected.key)} measured={measured} onReplay={startIndex === undefined ? undefined : replay} replaying={replaying} onStopReplay={stopReplay} onCopy={onCopy} onStep={onStep} />
        )}
        <div className="stage-main">
        <div className="screen-box" hidden={view !== "screen" && !replaying}>
          <div className={`phone${empty ? (placeholder?.title ? " blank" : " waiting") : ""}`} style={ratioStyle(header?.width, header?.height)}>
            <canvas ref={canvas} hidden={empty} aria-label="Device screen" />
            {bounds && header && <BoundsOverlay sample={bounds} header={header} />}
            <canvas ref={tapCanvas} className="tap-rings" hidden={empty} aria-hidden="true" />
            {placeholder && (
              <p>
                {placeholder.title && <strong>{placeholder.title}</strong>}
                {placeholder.text}
              </p>
            )}
          </div>
          {replaying && (
            <p className="stage-note" role="status">
              Replaying the action, with 1 s before and after
            </p>
          )}
          {view === "screen" && selected && startIndex === undefined && !empty && (
            <p className="stage-note">
              {notYet ? "Waiting for the video of this action." : goneText(maxSeconds)}
              {!notYet && feed.pictures.has(selected.key) && (
                <button className="link" onClick={() => onView("pair")}>
                  See before &amp; after
                </button>
              )}
            </p>
          )}
          {inspectBounds && (
            <p className="stage-note" role="status">
              {!attachment
                ? "No connection holds the device, so its elements cannot be read."
                : hierarchy?.error ||
                  (bounds
                    ? `${bounds.nodes.length} elements, read in ${Math.round(Number(bounds.dumpDurationNs) / 1e6)} ms`
                    : live
                      ? "Reading the elements"
                      : "No elements were read near this frame.")}
            </p>
          )}
          {decodeError && (
            <p className="stage-note bad" role="alert">
              <Icon.Alert /> {decodeError}
            </p>
          )}
        </div>
        {view === "pair" && !replaying && <BeforeAfter key={selected?.key} action={selected} pictures={feed.pictures} />}
        {view === "story" && (
          <Storyboard
            actions={actions}
            pictures={feed.pictures}
            version={versions.pictures}
            selected={selected}
            onOpen={(key) => {
              onSelect(key);
              onView("pair");
            }}
          />
        )}
        </div>
        {view === "pair" && failure}
      </div>
      <div className="transport">
        <button
          className="icon-button"
          disabled={empty}
          aria-label={paused ? "Play" : "Pause"}
          title={paused ? "Play (space)" : "Pause (space)"}
          onClick={() => {
            browse();
            if (paused) play(position);
            else pause(position);
          }}
        >
          {paused ? <Icon.Play /> : <Icon.Pause />}
        </button>
        <button
          className={`live-button${live ? " on" : ""}${stale ? " stale" : ""}`}
          disabled={empty}
          onClick={() => {
            browse();
            goLive();
          }}
          title={stale ? "The newest picture; it is not live now" : live ? "Showing the screen as it is now" : "Go live (L)"}
          aria-label={stale ? "Newest picture, not live" : live ? "Live" : `Go live, now ${duration(behindS)} behind`}
        >
          <span className="dot" /> {stale ? (live ? "Not live" : "Newest") : live ? "Live" : "Go live"}
        </button>
        <span className="time">
          {pictured ? clock(selected.event.atEpochMs) : current ? clock(current.receivedEpochMs) : ""}
          {!live && !away && <small>−{duration(behindS)}</small>}
          {away && <small>{notYet ? "video on its way" : "no video"}</small>}
        </span>
        <Track
          buffer={buffer}
          version={versions.video}
          live={live || away}
          position={position}
          actions={actions}
          selected={selected}
          running={running}
          marks={marks}
          clip={clip}
          measured={view === "pair" || startIndex === undefined ? "" : measured}
          away={away ? (notYet ? "" : `◂ ${clock(selected.event.atEpochMs)}, before the kept video`) : undefined}
          log={feed.log.rows}
          logVersion={versions.log}
          perf={feed.perf}
          perfVersion={versions.perf}
          onSeek={(index) => {
            browse();
            pause(index);
          }}
          onSelect={onSelect}
          onLogTick={onLogTick}
        />
      </div>
      {clip && !buffer.empty && (
        <div className="clip-bar" role="group" aria-label="Clip">
          <span className="clip-range-text">
            {clip.around && <span className="clip-around">Around {clip.around}</span>}
            From <strong>{clock(buffer.at(Math.max(clip.from, buffer.first)).receivedEpochMs)}</strong> to{" "}
            <strong>{clock(buffer.at(Math.min(clip.to, buffer.end - 1)).receivedEpochMs)}</strong> ·{" "}
            {duration(Math.max(0, Number(buffer.timeline(Math.min(clip.to, buffer.end - 1)) - buffer.timeline(Math.max(clip.from, buffer.first))) / 1e9))}
          </span>
          <button className="button" onClick={() => setClip({ from: Math.min(position, clip.to), to: clip.to })}>
            Set start here
          </button>
          <button className="button" onClick={() => setClip({ from: clip.from, to: Math.max(position, clip.from) })}>
            Set end here
          </button>
          <button className="button" onClick={() => setClip(undefined)}>
            Cancel
          </button>
          <button className="button primary" disabled={busy} onClick={saveClip}>
            Save clip
          </button>
        </div>
      )}
    </section>
  );
}

/** Whether [action] is newer than the newest frame (its video has not arrived yet). */
function pending(buffer: FrameBuffer, action: Action): boolean {
  const newest = buffer.newest();
  const started = action.event.startedMonotonicNs;
  return Boolean(newest && started !== undefined && buffer.headerAt(buffer.end - 1).clockId === action.event.clockId && started > newest.receivedMonotonicNs);
}

/** Why there is no video of a moment. It may be too old, or from before a page was open. */
const goneText = (maxSeconds: number) => `The watcher has no video from then. It keeps the last ${maxSeconds} s while a page watches the device.`;
