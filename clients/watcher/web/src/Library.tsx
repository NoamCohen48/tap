// Saved recordings and clips: find, select and delete them, see how full the library is, and
// play one (its parts back to back) with its actions and the device log beside it.

import { fromJson, type JsonValue } from "@bufbuild/protobuf";
import { useCallback, useEffect, useMemo, useRef, useState, type PointerEvent as ReactPointerEvent } from "react";
import { api, errorText } from "./api";
import { connectionLabel, describe, failed, summary } from "@parts/describe";
import { bytes, dateTime, duration, plural } from "@parts/format";
import { LoggedEventSchema } from "./gen/event_log_pb";
import { RecordingKind, type ListRecordingsResponse, type Recording } from "./gen/watcher_pb";
import * as Icon from "./icons";
import { onListKey, reveal } from "./scroll";
import { testsLine } from "./TestLabel";
import { onTabListKey } from "./tabs";
import { savedRows, tickLabel, ticks, type LogRow } from "./log";
import { LogPanel } from "./LogPanel";
import { savedPerformance, type PerfStore } from "./perf";
import { LANE_PX, PerfLanes, TRACK_PX } from "./PerfLanes";
import { Overview, useZoom, ZoomControls } from "./zoom";

type Kind = "all" | "recordings" | "clips";

type Props = {
  library?: ListRecordingsResponse;
  /** Each known serial's device name. */
  names: ReadonlyMap<string, string>;
  error: string;
  selected: string;
  onSelect: (id: string) => void;
  onChanged: () => void;
  notify: (message: string, failed?: boolean) => void;
};

export function Library({ library, names, error, selected, onSelect, onChanged, notify }: Props) {
  const recordings = useMemo(() => library?.recordings ?? [], [library]);
  const [query, setQuery] = useState("");
  const [kind, setKind] = useState<Kind>("all");
  const [checked, setChecked] = useState<Set<string>>(new Set());
  const [confirming, setConfirming] = useState<Recording[]>();

  const shown = useMemo(() => {
    const needle = query.trim().toLowerCase();
    return recordings.filter(
      (entry) =>
        (kind === "all" || (kind === "clips") === (entry.kind === RecordingKind.CLIP)) &&
        (!needle || [entry.serial, names.get(entry.serial) ?? "", ...entry.connectionNames.map(connectionLabel)].some((text) => text.toLowerCase().includes(needle))),
    );
  }, [recordings, names, query, kind]);
  // What is open stays open when a newer entry arrives or a filter hides it.
  const [open, setOpen] = useState("");
  const recording = recordings.find((entry) => entry.id === selected) ?? recordings.find((entry) => entry.id === open) ?? shown[0];
  const openId = recording?.id ?? "";
  useEffect(() => setOpen(openId), [openId]);

  // Forget checks on entries that are gone (deleted here, elsewhere, or expired).
  useEffect(() => {
    setChecked((current) => {
      const ids = new Set(recordings.map((entry) => entry.id));
      const kept = new Set([...current].filter((id) => ids.has(id)));
      return kept.size === current.size ? current : kept;
    });
  }, [recordings]);

  const toggle = (id: string) =>
    setChecked((current) => {
      const next = new Set(current);
      if (!next.delete(id)) next.add(id);
      return next;
    });
  const allShown = shown.length > 0 && shown.every((entry) => checked.has(entry.id));
  const checkedEntries = recordings.filter((entry) => checked.has(entry.id));

  const remove = async (entries: Recording[]) => {
    setConfirming(undefined);
    try {
      await api.deleteRecordings({ ids: entries.map((entry) => entry.id) });
      setChecked((current) => new Set([...current].filter((id) => !entries.some((entry) => entry.id === id))));
      onChanged();
      notify(entries.length === 1 ? `${kindName(entries[0])} deleted` : `${entries.length} saved videos deleted`);
    } catch (failure) {
      notify(`Could not delete: ${errorText(failure)}`, true);
    }
  };

  return (
    <div className="library">
      <nav className="library-list" aria-label="Saved recordings">
        <div className="library-head">
          <h2>Library</h2>
          {library && <Usage library={library} />}
          <div className="library-filters">
            <label className="search">
              <Icon.Search />
              <span className="sr-only">Search by device or test</span>
              <input type="search" placeholder="Device or test" value={query} onChange={(event) => setQuery(event.target.value)} />
            </label>
            <div className="segmented" role="group" aria-label="Show">
              {(["all", "recordings", "clips"] as const).map((value) => (
                <button key={value} aria-pressed={kind === value} onClick={() => setKind(value)}>
                  {value[0].toUpperCase() + value.slice(1)}
                </button>
              ))}
            </div>
          </div>
          {shown.length > 0 && (
            <div className={`selection-bar${checked.size ? " active" : ""}`}>
              <label className="check">
                <input
                  type="checkbox"
                  checked={allShown}
                  ref={(input) => {
                    if (input) input.indeterminate = checked.size > 0 && !allShown;
                  }}
                  onChange={() => setChecked(allShown ? new Set() : new Set(shown.map((entry) => entry.id)))}
                />
                {checked.size ? `${checked.size} selected · ${bytes(checkedEntries.reduce((sum, entry) => sum + Number(entry.bytes), 0))}` : "Select all"}
              </label>
              {checked.size > 0 && (
                <button className="button danger" onClick={() => setConfirming(checkedEntries)}>
                  <Icon.Trash /> Delete
                </button>
              )}
            </div>
          )}
        </div>
        {error && <p className="note bad">{error}</p>}
        {library && !recordings.length && (
          <div className="empty">
            <p>Nothing saved yet. Start a recording, or save a clip of the last two minutes, on a device's page.</p>
            <a className="button" href="#/live">
              <Icon.Phone /> Go to Devices
            </a>
          </div>
        )}
        {recordings.length > 0 && !shown.length && (
          <div className="empty">
            <p>{query.trim() ? `No ${kind === "all" ? "saved videos" : kind} match “${query.trim()}”.` : `No ${kind} yet.`}</p>
            <button
              className="link"
              onClick={() => {
                setQuery("");
                setKind("all");
              }}
            >
              Clear the filters
            </button>
          </div>
        )}
        {byDay(shown).map(([day, entries]) => (
          <section key={day} className="library-day" aria-label={day}>
            <h3>{day}</h3>
            <ul>
              {entries.map((entry) => (
                <li key={entry.id} className={`entry-row${entry === recording ? " selected" : ""}`}>
                  <input type="checkbox" aria-label={`Select the ${kindName(entry).toLowerCase()} of ${entry.serial} from ${dateTime(entry.createdEpochMs)}`} checked={checked.has(entry.id)} onChange={() => toggle(entry.id)} />
                  <button className="entry" aria-current={entry === recording} onClick={() => onSelect(entry.id)}>
                    <span className="entry-top">
                      <Title entry={entry} names={names} />
                      {entry.failures > 0 && (
                        <span className="fail-count" title={plural(entry.failures, "failed action")}>
                          {entry.failures} failed
                        </span>
                      )}
                    </span>
                    <span className="entry-meta">
                      {kindName(entry)}
                      {entry.connectionNames.length > 0 && ` on ${names.get(entry.serial) ?? entry.serial}`}
                    </span>
                    <span className="entry-meta">
                      {timeOfDay(entry.createdEpochMs)} · {duration(entry.durationSeconds)} · {plural(entry.actions, "action")} · {bytes(entry.bytes)}
                    </span>
                  </button>
                </li>
              ))}
            </ul>
          </section>
        ))}
        {library?.directory && (
          <p className="hint" title={library.directory}>
            Saved in <code>{library.directory}</code>
          </p>
        )}
      </nav>
      {recording ? <Viewer key={recording.id} recording={recording} names={names} onDelete={() => setConfirming([recording])} notify={notify} /> : (
        <div className="viewer empty-viewer">
          <p>{recordings.length ? "Select a recording or clip to play it." : library ? "Saved recordings and clips play here." : ""}</p>
        </div>
      )}
      {confirming && <ConfirmDelete entries={confirming} onCancel={() => setConfirming(undefined)} onConfirm={() => remove(confirming)} />}
    </div>
  );
}

/** What was saved: the test that ran, else the device. */
function Title({ entry, names }: { entry: Recording; names: ReadonlyMap<string, string> }) {
  const tests = testsLine(entry.connectionNames);
  if (!tests) return <span className="entry-title">{names.get(entry.serial) ?? entry.serial}</span>;
  return (
    <span className="entry-title" title={entry.connectionNames.map(connectionLabel).join("\n")}>
      {tests.first}
      {tests.more > 0 && <small> and {tests.more} more</small>}
    </span>
  );
}

/** How full the library is, and what happens to old entries. */
function Usage({ library }: { library: ListRecordingsResponse }) {
  const used = Number(library.usedBytes);
  const max = Number(library.maxBytes) || 1;
  const ratio = Math.min(1, used / max);
  const tone = ratio >= 0.95 ? "bad" : ratio >= 0.8 ? "warn" : "ok";
  return (
    <div className="usage">
      <div className="usage-line">
        <span>
          <strong>{bytes(used)}</strong> of {bytes(max)} used
        </span>
        <span>{Math.round(ratio * 100)}%</span>
      </div>
      <div className={`meter ${tone}`} role="meter" aria-label="Library space used" aria-valuemin={0} aria-valuemax={max} aria-valuenow={used} aria-valuetext={`${bytes(used)} of ${bytes(max)}`}>
        <span style={{ width: `${ratio * 100}%` }} />
      </div>
      {tone === "ok" ? (
        <p className="note">{library.keepDays ? `Deleted automatically after ${plural(library.keepDays, "day")}.` : "Kept until you delete them."}</p>
      ) : (
        <p className={`note ${tone}`}>{ratio >= 1 ? "Full: new recordings and clips are refused until you delete some." : "Nearly full: delete recordings you no longer need."}</p>
      )}
    </div>
  );
}

function kindName(entry: Recording): string {
  return entry.kind === RecordingKind.CLIP ? "Clip" : "Recording";
}

function timeOfDay(epochMs: bigint): string {
  return new Date(Number(epochMs)).toLocaleTimeString(undefined, { hour: "2-digit", minute: "2-digit" });
}

/** Entries grouped by the day they were made (they arrive newest first). */
function byDay(entries: Recording[]): [string, Recording[]][] {
  const today = new Date().toDateString();
  const yesterday = new Date(Date.now() - 86_400_000).toDateString();
  const groups = new Map<string, Recording[]>();
  for (const entry of entries) {
    const date = new Date(Number(entry.createdEpochMs));
    const key = date.toDateString();
    const label = key === today ? "Today" : key === yesterday ? "Yesterday" : date.toLocaleDateString(undefined, { weekday: "short", day: "numeric", month: "short", year: "numeric" });
    groups.set(label, [...(groups.get(label) ?? []), entry]);
  }
  return [...groups];
}


type Part = { file: string; width: number; height: number; start: number; duration: number };
type Step = { part: number; partOffset: number; offset: number; summary: string; failed: boolean; connection: string; partial: boolean };

type StepsJson = {
  parts: { file: string; width: number; height: number; startUs: string; durationUs: string }[];
  actions: { connection: string; event: JsonValue; part: number; videoOffsetUs: string; offsetUs: string; partial: boolean }[];
};

/** One saved entry: its parts played back to back on one timeline, and its actions beside it. */
function Viewer({ recording, names, onDelete, notify }: { recording: Recording; names: ReadonlyMap<string, string>; onDelete: () => void; notify: Props["notify"] }) {
  const video = useRef<HTMLVideoElement>(null);
  const list = useRef<HTMLOListElement>(null);
  const [loaded, setLoaded] = useState<{ parts: Part[]; steps: Step[] }>();
  const [stepsError, setStepsError] = useState("");
  // The saved device log; `missing` for an entry saved before the watcher kept logs.
  const [log, setLog] = useState<{ rows: LogRow[]; error: string; missing: boolean }>();
  const [side, setSide] = useState<"actions" | "log">("actions");
  const [logSeq, setLogSeq] = useState<bigint>();
  const [part, setPart] = useState(0);
  const [time, setTime] = useState(0);
  const [playing, setPlaying] = useState(false);
  // Where to go once the part's file has loaded, and whether to keep playing there.
  const pendingSeek = useRef<{ seconds: number; play: boolean }>(undefined);
  const base = `/recordings/${encodeURIComponent(recording.id)}`;

  useEffect(() => {
    const abort = new AbortController();
    fetch(`${base}/steps.json`, { signal: abort.signal })
      .then((response) => (response.ok ? response.json() : Promise.reject(new Error(`steps.json: HTTP ${response.status}`))))
      .then((json: StepsJson) =>
        setLoaded({
          parts: json.parts.map((entry) => ({ file: entry.file, width: entry.width, height: entry.height, start: Number(entry.startUs) / 1e6, duration: Number(entry.durationUs) / 1e6 })),
          steps: json.actions.map((action) => {
            const event = fromJson(LoggedEventSchema, action.event, { ignoreUnknownFields: true });
            return {
              part: action.part,
              partOffset: Number(action.videoOffsetUs) / 1e6,
              offset: Number(action.offsetUs) / 1e6,
              summary: summary(describe(event)),
              failed: failed(event),
              connection: connectionLabel(action.connection),
              partial: action.partial,
            };
          }),
        }),
      )
      .catch((failure) => {
        if (!abort.signal.aborted) setStepsError(errorText(failure));
      });
    return () => abort.abort();
  }, [base]);

  useEffect(() => {
    const abort = new AbortController();
    setLog(undefined);
    setLogSeq(undefined);
    fetch(`${base}/log.json`, { signal: abort.signal })
      .then((response) => {
        if (response.status === 404) return setLog({ rows: [], error: "", missing: true });
        if (!response.ok) throw new Error(`log.json: HTTP ${response.status}`);
        return response.json().then((json) => setLog({ rows: savedRows(json), error: "", missing: false }));
      })
      .catch((failure) => {
        if (!abort.signal.aborted) setLog({ rows: [], error: errorText(failure), missing: false });
      });
    return () => abort.abort();
  }, [base]);

  // The samples of a performance capture that ran during it; most recordings have none.
  const [perf, setPerf] = useState<PerfStore>();
  const measured = recording.performanceSamples > 0;
  useEffect(() => {
    const abort = new AbortController();
    setPerf(undefined);
    if (!measured) return;
    fetch(`${base}/performance.json`, { signal: abort.signal })
      .then((response) => (response.ok ? response.json() : Promise.reject(new Error(`performance.json: HTTP ${response.status}`))))
      .then((json) => setPerf(savedPerformance(json)))
      .catch((failure) => {
        if (!abort.signal.aborted) notify(`Could not read the performance samples: ${errorText(failure)}`, true);
      });
    return () => abort.abort();
  }, [base, measured, notify]);

  // The playhead moves every frame while playing (timeupdate alone is ~4 Hz).
  useEffect(() => {
    if (!playing) return;
    let frame = requestAnimationFrame(function tick() {
      if (video.current) setTime(video.current.currentTime);
      frame = requestAnimationFrame(tick);
    });
    return () => cancelAnimationFrame(frame);
  }, [playing]);

  const parts = loaded?.parts ?? [];
  const steps = loaded?.steps;
  const last = parts[parts.length - 1];
  const total = last ? last.start + last.duration : recording.durationSeconds;
  // The position on the whole recording's timeline (the parts back to back).
  const position = (parts[part]?.start ?? 0) + time;
  const current = useMemo(() => {
    let index = -1;
    steps?.forEach((step, i) => {
      if (step.offset <= position + 0.05) index = i;
    });
    return index;
  }, [steps, position]);

  useEffect(() => {
    reveal(list.current, list.current?.querySelector('[aria-current="true"]'));
  }, [current, side]);

  const logRows = log?.rows ?? NO_ROWS;
  // The last entry the daemon got at or before the frame on screen.
  const logAt = useMemo(() => {
    let seq = 0n;
    for (const row of logRows) {
      if (row.video!.offset > position + 0.05) break;
      seq = row.seq;
    }
    return seq;
  }, [logRows, position]);
  const notable = useMemo(() => logRows.filter((row) => row.notable), [logRows]);
  const logTime = useCallback((row: LogRow) => offsetTime(row.video!.offset), []);

  /** Shows `seconds` into part `index`, loading that part's file first when needed. */
  const go = (index: number, seconds: number, play: boolean) => {
    const element = video.current;
    if (!element) return;
    if (index === part) {
      element.currentTime = seconds;
      setTime(seconds);
      if (play) void element.play().catch(() => undefined);
      else element.pause();
    } else {
      pendingSeek.current = { seconds, play };
      setPart(index);
      setTime(seconds);
    }
  };
  /** Seeks the whole recording: a time between two parts shows the start of the next. */
  const seek = (seconds: number, play = playing) => {
    if (!parts.length) return;
    const at = Math.min(Math.max(0, seconds), total);
    let index = Math.max(0, parts.findLastIndex((entry) => entry.start <= at));
    if (at >= parts[index].start + parts[index].duration && index + 1 < parts.length) index += 1;
    go(index, Math.min(Math.max(0, at - parts[index].start), parts[index].duration), play);
  };
  const toggle = () => {
    const element = video.current;
    if (!element) return;
    if (!element.paused) element.pause();
    else if (position >= total - 0.1) seek(0, true);
    else void element.play().catch(() => undefined);
  };
  const step = (index: number) => {
    const target = steps?.[index];
    if (target) go(target.part, target.partOffset, false);
  };
  const pickLog = (row: LogRow | undefined) => {
    setLogSeq(row?.seq);
    if (row?.video) go(row.video.part, row.video.partOffset, false);
  };

  // Keyboard, as on a device's page: space, ←/→ (shift: 5 s), j/k for the next / previous action.
  const keys = useRef<(event: KeyboardEvent) => void>(undefined);
  keys.current = (event) => {
    if (event.target instanceof HTMLElement && event.target.closest("input, textarea, select, dialog")) return;
    if (event.metaKey || event.ctrlKey || event.altKey) return;
    if (event.key === " ") {
      if (event.target instanceof HTMLElement && event.target.closest("button, summary, a")) return;
      event.preventDefault();
      toggle();
    } else if (event.key === "ArrowLeft" || event.key === "ArrowRight") {
      event.preventDefault();
      seek(position + (event.key === "ArrowLeft" ? -1 : 1) * (event.shiftKey ? 5 : 1));
    } else if (side !== "actions") {
      // j / k move through the actions, which are not on screen.
    } else if (event.key === "j") {
      step(current + 1);
    } else if (event.key === "k" && steps?.length) {
      // At an action, k goes to the one before; between two, back to the one just passed.
      step(current >= 0 && position - steps[current].offset < 0.3 ? current - 1 : current);
    }
  };
  useEffect(() => {
    const onKey = (event: KeyboardEvent) => keys.current?.(event);
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, []);

  const file = parts[part]?.file ?? "video-1.mp4";
  return (
    <section className="viewer" aria-label={`${kindName(recording)} of ${recording.serial}`}>
      <header className="viewer-head">
        <div className="viewer-title">
          <h2>
            <Title entry={recording} names={names} />
          </h2>
          <p className="entry-meta">
            {kindName(recording)} on {names.get(recording.serial) ?? recording.serial} · {dateTime(recording.createdEpochMs)} · {duration(recording.durationSeconds)} · {plural(recording.actions, "action")}
            {recording.logEntries > 0 && ` · ${recording.logEntries} log ${recording.logEntries === 1 ? "entry" : "entries"}`} · {bytes(recording.bytes)}
            {parts.length > 1 && ` · ${parts.length} parts`}
            {recording.ended && recording.ended !== "stopped" && ` · ended: ${recording.ended}`}
          </p>
        </div>
        <span className="spacer" />
        <a className="button primary" href={`${base}.zip`} download>
          <Icon.Download /> Download
        </a>
        <a className="button" href={`${base}/steps.json`} download={`${recording.id}-steps.json`} title="The actions and their video offsets, as JSON">
          steps.json
        </a>
        {log && !log.missing && (
          <a className="button" href={`${base}/log.json`} download={`${recording.id}-log.json`} title="The device log during the video and each entry's video offset, as JSON">
            log.json
          </a>
        )}
        {measured && (
          <a className="button" href={`${base}/performance.json`} download={`${recording.id}-performance.json`} title="The frame, memory and CPU samples a test's performance capture read during the video, as JSON">
            performance.json
          </a>
        )}
        <button className="icon-button danger" aria-label={`Delete this ${kindName(recording).toLowerCase()}`} title="Delete" onClick={onDelete}>
          <Icon.Trash />
        </button>
      </header>
      <div className="viewer-body">
        <div className="viewer-screen">
          <video
            ref={video}
            className="viewer-video"
            src={`${base}/${file}`}
            preload="auto"
            aria-label="Recorded screen (click to play or pause)"
            onClick={toggle}
            onPlay={() => setPlaying(true)}
            onPause={() => setPlaying(false)}
            onLoadedMetadata={(event) => {
              const seek = pendingSeek.current;
              pendingSeek.current = undefined;
              if (!seek) return;
              event.currentTarget.currentTime = seek.seconds;
              if (seek.play) void event.currentTarget.play().catch(() => undefined);
            }}
            onTimeUpdate={(event) => setTime(event.currentTarget.currentTime)}
            onEnded={() => {
              if (part + 1 < parts.length) go(part + 1, 0, true);
            }}
          />
          <div className="transport">
            <button className="icon-button" aria-label={playing ? "Pause" : "Play"} title={playing ? "Pause (space)" : "Play (space)"} onClick={toggle} disabled={!loaded}>
              {playing ? <Icon.Pause /> : <Icon.Play />}
            </button>
            <span className="time">
              {clockTime(position)} / {clockTime(total)}
            </span>
            <RecordingTrack
              total={total}
              position={position}
              parts={parts}
              steps={steps ?? []}
              current={current}
              log={notable}
              perf={perf}
              onSeek={(seconds) => seek(seconds)}
              onStep={step}
              onLog={(row) => {
                pickLog(row);
                setSide("log");
              }}
            />
          </div>
        </div>
        <div className="side viewer-side">
        <div className="side-tabs" role="tablist" aria-label="Beside the video" onKeyDown={onTabListKey}>
          <button role="tab" id="tab-actions" aria-controls="panel-actions" aria-selected={side === "actions"} tabIndex={side === "actions" ? 0 : -1} onClick={() => setSide("actions")}>
            Actions <span className="count">{steps?.length ?? 0}</span>
          </button>
          <button role="tab" id="tab-log" aria-controls="panel-log" aria-selected={side === "log"} tabIndex={side === "log" ? 0 : -1} onClick={() => setSide("log")}>
            Log <span className="count">{logRows.length}</span>
          </button>
        </div>
        <LogPanel
          rows={logRows}
          version={0}
          time={logTime}
          timeLabel="In the video"
          at={logAt}
          selected={logSeq}
          onPick={pickLog}
          hidden={side !== "log"}
          note={log?.error || undefined}
          empty={
            !log
              ? "Loading…"
              : log.missing
                ? "This entry was saved before the watcher kept device logs."
                : `The device logged nothing during this ${kindName(recording).toLowerCase()}, or its log capture was off.`
          }
        />
        <div className="rows-panel" role="tabpanel" id="panel-actions" aria-labelledby="tab-actions" hidden={side !== "actions"}>
        <ol ref={list} className="rows viewer-steps" aria-label="Actions in this recording" onKeyDown={(event) => onListKey(event, "button.row")}>
          {!loaded && !stepsError && <li className="empty">Loading…</li>}
          {stepsError && <li className="empty bad">{stepsError}</li>}
          {steps?.length === 0 && <li className="empty">No actions ran during this {kindName(recording).toLowerCase()}.</li>}
          {steps?.map((entry, index) => (
            <li key={index}>
              <button className={`row${entry.failed ? " failed" : ""}${index === current ? " selected" : ""}`} aria-current={index === current} aria-label={`${entry.summary}, at ${clockTime(entry.offset)}`} tabIndex={index === Math.max(0, current) ? 0 : -1} onClick={() => step(index)}>
                <span className="row-time">{clockTime(entry.offset)}</span>
                <span className="row-main">
                  <span className="row-line" title={entry.summary}>
                    {entry.summary}
                  </span>
                  <span className="row-meta">
                    {entry.connection}
                    {entry.partial && " · partly outside the video"}
                  </span>
                </span>
              </button>
            </li>
          ))}
        </ol>
        </div>
        </div>
      </div>
    </section>
  );
}

const NO_ROWS: LogRow[] = [];

type TrackProps = {
  total: number;
  position: number;
  parts: Part[];
  steps: Step[];
  current: number;
  /** The log's markers, errors and gaps. */
  log: LogRow[];
  perf?: PerfStore;
  onSeek: (seconds: number) => void;
  onStep: (index: number) => void;
  onLog: (row: LogRow) => void;
};

/** The recording (or the zoomed part of it): actions as markers, where the stream changed as
 * dashed ticks, and the log's markers, errors and gaps under the rail. */
function RecordingTrack({ total, position, parts, steps, current, log, perf, onSeek, onStep, onLog }: TrackProps) {
  const track = useRef<HTMLDivElement>(null);
  const zoom = useZoom(track, total, position, false);
  const fraction = (seconds: number) => (total > 0 ? zoom.fraction(seconds) : 0);
  const shown = (seconds: number) => fraction(seconds) >= 0 && fraction(seconds) <= 1;
  const at = (seconds: number) => Math.min(1, Math.max(0, fraction(seconds))) * 100;
  const lanes = useMemo(() => perf?.lanes() ?? [], [perf]);
  const seekTo = (event: ReactPointerEvent) => {
    const box = track.current?.getBoundingClientRect();
    if (box) onSeek(zoom.at(Math.min(1, Math.max(0, (event.clientX - box.left) / box.width))));
  };
  return (
    <div className={`scrubber${lanes.length ? " with-lanes" : ""}`}>
    <div
      ref={track}
      className={`track${zoom.zoomed ? " zoomed" : ""}`}
      style={lanes.length ? { height: TRACK_PX + lanes.length * LANE_PX } : undefined}
      role="slider"
      tabIndex={0}
      onKeyDown={(event) => {
        if (event.key !== "Home" && event.key !== "End") return;
        event.preventDefault();
        onSeek(event.key === "Home" ? 0 : total);
      }}
      aria-label="Position in the recording"
      aria-valuemin={0}
      aria-valuemax={Math.round(total)}
      aria-valuenow={Math.round(position)}
      aria-valuetext={`${clockTime(position)} of ${clockTime(total)}`}
      onPointerDown={(event) => {
        if ((event.target as HTMLElement).closest(".marker")) return;
        event.currentTarget.setPointerCapture(event.pointerId);
        seekTo(event);
      }}
      onPointerMove={(event) => {
        if (event.currentTarget.hasPointerCapture(event.pointerId)) seekTo(event);
      }}
    >
      <div className="rail" />
      <div className="played" style={{ width: `${at(position)}%` }} />
      {parts.slice(1).map((entry, index) => {
        if (!shown(entry.start)) return null;
        const label = streamChange(parts[index], entry);
        return <span key={entry.file} className="stream-change" style={{ left: `${at(entry.start)}%` }} data-tip={label} aria-label={label} role="img" />;
      })}
      {steps.map((entry, index) => shown(entry.offset) && (
        <button
          key={index}
          className={`marker${entry.failed ? " failed" : ""}${index === current ? " selected" : ""}`}
          style={{ left: `${at(entry.offset)}%` }}
          data-tip={entry.summary}
          aria-label={entry.summary}
          tabIndex={-1}
          onClick={() => onStep(index)}
        />
      ))}
      {ticks(log, (row) => fraction(row.video!.offset)).map((tick) => (
        <button
          key={String(tick.row.seq)}
          className={`marker log-tick${tick.row.bad ? " bad" : ""}`}
          style={{ left: `${tick.at * 100}%` }}
          data-tip={tickLabel(tick)}
          aria-label={tickLabel(tick)}
          tabIndex={-1}
          onClick={() => onLog(tick.row)}
        />
      ))}
      {shown(position) && <div className="head" style={{ left: `${at(position)}%` }} />}
      <Overview zoom={zoom} />
      {lanes.length > 0 && (
        <PerfLanes lanes={lanes} fraction={(point) => fraction(point.offset!)} version={`${total}:${zoom.shown.start}:${zoom.shown.end}`} head={fraction(position)} track={track} />
      )}
    </div>
    <ZoomControls zoom={zoom} />
    </div>
  );
}

function streamChange(previous: Part, next: Part): string {
  const rotated = previous.width === next.height && previous.height === next.width;
  return rotated ? `Rotated to ${next.width > next.height ? "landscape" : "portrait"}` : `Video restarted (${next.width}×${next.height})`;
}

/** 0:07, 1:05, 1:02:03: a player clock. */
function clockTime(seconds: number): string {
  const total = Math.max(0, Math.floor(seconds));
  const h = Math.floor(total / 3600);
  const m = Math.floor((total % 3600) / 60);
  const s = String(total % 60).padStart(2, "0");
  return h ? `${h}:${String(m).padStart(2, "0")}:${s}` : `${m}:${s}`;
}

/** 0:07.250: a log entry's place in the recording. */
function offsetTime(seconds: number): string {
  const ms = Math.max(0, Math.round(seconds * 1000));
  return `${clockTime(ms / 1000)}.${String(ms % 1000).padStart(3, "0")}`;
}

/** Asks before deleting: what goes, how much space it frees, and that it cannot be undone. */
function ConfirmDelete({ entries, onCancel, onConfirm }: { entries: Recording[]; onCancel: () => void; onConfirm: () => void }) {
  const dialog = useRef<HTMLDialogElement>(null);
  useEffect(() => {
    const element = dialog.current;
    if (element && !element.open) element.showModal();
  }, []);
  const size = bytes(entries.reduce((sum, entry) => sum + Number(entry.bytes), 0));
  const clips = entries.filter((entry) => entry.kind === RecordingKind.CLIP).length;
  const single = entries.length === 1 ? entries[0] : undefined;
  const title = single ? `Delete this ${kindName(single).toLowerCase()}?` : `Delete ${entries.length} saved videos?`;
  const detail = single
    ? `${single.serial}, ${dateTime(single.createdEpochMs)}, ${size}.`
    : `${[entries.length - clips && plural(entries.length - clips, "recording"), clips && plural(clips, "clip")].filter(Boolean).join(" and ")}, ${size}.`;
  return (
    <dialog ref={dialog} className="dialog" aria-labelledby="confirm-delete-title" onClose={onCancel}>
      <h2 id="confirm-delete-title">{title}</h2>
      <p>
        {detail} The video files, their steps and their log are removed from disk; this cannot be undone.
      </p>
      <div className="dialog-actions">
        <button className="button" autoFocus onClick={() => dialog.current?.close()}>
          Cancel
        </button>
        <button className="button danger" onClick={onConfirm}>
          <Icon.Trash /> Delete
        </button>
      </div>
    </dialog>
  );
}
