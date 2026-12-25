// One opened device: who it is, its screen and pictures, its actions and its log. Mounted per
// device, so a new one starts live, unfiltered and with nothing selected.

import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { endedMs } from "./activity";
import { errorText } from "./api";
import { FailureAside } from "./FailureAside";
import { appsOf, callSpan, failureReport, failureSpan, problems, rowsIn } from "./failure";
import { filterActions, stepAction, stepFailure, NO_FILTER, type Filter } from "./steps";
import { DeviceHeader } from "./DeviceHeader";
import { readout, type FleetDevice } from "./fleet";
import { clockMs } from "@parts/format";
import type { ActiveRecording, Recording } from "./gen/watcher_pb";
import { store, useDevice, usePageVisible } from "./hooks";
import { rowAt, type LogRow } from "./log";
import { LogPanel } from "./LogPanel";
import { Stage, type Moment, type SeekRequest, type StageView } from "./Stage";
import { onTabListKey } from "./tabs";
import { Timeline } from "./Timeline";
import type { FrameBuffer, Limits } from "./video";

/** The opened device, and the action to show: its newest failure this viewer has not seen. */
export type Opening = { serial: string; openOn?: string };
/** When what the page shows stopped being current, and whether the watcher itself is gone. */
export type Lost = { at: number; watcher: boolean };

type Props = {
  serial: string;
  /** Undefined until the inventory is in, or when the daemon does not list the device. */
  entry?: FleetDevice;
  /** The inventory is in. */
  listed: boolean;
  index: number;
  count: number;
  limits?: Limits;
  /** A new object each time the device is opened, also when it was open already. */
  opening: Opening;
  lost?: Lost;
  recording?: ActiveRecording;
  onRecordingChanged: () => void;
  onSaved: (recording: Recording) => void;
  notify: (message: string, failed?: boolean) => void;
  onWall: () => void;
  onStepDevice: (dir: 1 | -1) => void;
};

export function DeviceView({ serial, entry, listed, index, count, limits, opening, lost, recording, onRecordingChanged, onSaved, notify, onWall, onStepDevice }: Props) {
  const [selectedKey, setSelectedKey] = useState(opening.openOn);
  const [view, setView] = useState<StageView>(opening.openOn ? "pair" : "screen");
  const [filter, setFilter] = useState<Filter>(NO_FILTER);
  const [side, setSide] = useState<"actions" | "log">("actions");
  // The picked log entry, the place in the video it asked for, and where the video is.
  const [logSeq, setLogSeq] = useState<bigint>();
  const [seekRequest, setSeekRequest] = useState<SeekRequest>();
  const [playhead, setPlayhead] = useState<Moment>();

  const frames = useRef<(buffer: FrameBuffer) => void>(() => undefined);
  const feed = useDevice(serial, limits, (buffer) => frames.current(buffer));

  const { actions, failures, running, marks } = store.device(serial);
  const visible = useMemo(() => filterActions(actions, filter), [actions, filter]);
  const selected = useMemo(() => actions.find((action) => action.key === selectedKey), [actions, selectedKey]);

  // Opened again from its tile, for a failure that came since.
  const shownOpening = useRef(opening);
  useEffect(() => {
    if (shownOpening.current === opening) return;
    shownOpening.current = opening;
    if (!opening.openOn) return;
    setSelectedKey(opening.openOn);
    setView("pair");
  }, [opening]);

  // A new selection shows its pictures; someone already going through the video stays there.
  const onSelect = useCallback(
    (key: string | undefined) => {
      setSelectedKey(key);
      setView((current) => (key === undefined ? (current === "pair" ? "screen" : current) : current === "screen" && selectedKey !== undefined ? "screen" : "pair"));
    },
    [selectedKey],
  );
  const onStep = useCallback(
    (dir: 1 | -1) => {
      const next = stepAction(visible, selected, dir);
      if (next) onSelect(next.key);
    },
    [visible, selected, onSelect],
  );
  const onFailure = useCallback(
    (dir: 1 | -1) => {
      const next = stepFailure(actions, selected, dir);
      if (next) onSelect(next.key);
    },
    [actions, selected, onSelect],
  );

  // A failure is seen once it is selected, or when it happened while the viewer watched the live
  // screen. Any other one stays new, here as on the wall.
  const unseen = store.unseen(serial);
  const visiblePage = usePageVisible();
  const watching = view === "screen" && playhead === undefined && visiblePage && !lost;
  const watchingSince = useRef<number>(undefined);
  if (!watching) watchingSince.current = undefined;
  else watchingSince.current ??= Date.now();
  useEffect(() => {
    if (selected && unseen.includes(selected)) store.markSeen(serial, endedMs(selected));
    else if (unseen.length && watchingSince.current !== undefined && endedMs(unseen[0]) >= watchingSince.current) store.markSeen(serial, endedMs(unseen.at(-1)!));
  }, [serial, selected, unseen, watching]);
  const onUnseen = () => {
    const oldest = store.unseen(serial)[0];
    if (!oldest) return;
    setSelectedKey(oldest.key);
    setView("pair");
  };

  // j/k: next or previous action; n/N: failure; c: pictures or video; s: storyboard; Esc: clear.
  useEffect(() => {
    const onKey = (event: KeyboardEvent) => {
      if (event.target instanceof HTMLElement && event.target.closest("input, textarea, select")) return;
      if (event.metaKey || event.ctrlKey || event.altKey) return;
      if (event.key === "j" || event.key === "k") onStep(event.key === "j" ? 1 : -1);
      else if (event.key === "n" || event.key === "N") onFailure(event.key === "n" ? 1 : -1);
      else if (event.key === "c" || event.key === "C") setView((current) => (current === "pair" ? "screen" : "pair"));
      else if (event.key === "s" || event.key === "S") setView((current) => (current === "story" ? "screen" : "story"));
      else if (event.key === "Escape") onSelect(undefined);
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [onStep, onFailure, onSelect]);

  // Picking a log entry shows the screen when the daemon got it.
  const onPickLog = useCallback((row: LogRow | undefined) => {
    setLogSeq(row?.seq);
    if (row) setSeekRequest((last) => ({ id: (last?.id ?? 0) + 1, clockId: row.clockId, ns: row.ns }));
  }, []);
  /** From beside the pictures: opens the entry, and its screen if the video still has it. */
  const onPickProblem = (row: LogRow) => {
    setSide("log");
    setLogSeq(row.seq);
    setSeekRequest((last) => ({ id: (last?.id ?? 0) + 1, clockId: row.clockId, ns: row.ns, optional: true }));
  };
  // A log tick on the scrubber: the screen is already there, so only open the entry.
  const onLogTick = useCallback((row: LogRow) => {
    setLogSeq(row.seq);
    setSide("log");
  }, []);
  const logRows = feed.log.rows;
  const logVersion = feed.versions.log;
  // eslint-disable-next-line react-hooks/exhaustive-deps
  const logAt = useMemo(() => (playhead ? (rowAt(logRows, playhead.clockId, playhead.ns)?.seq ?? 0n) : undefined), [playhead, logRows, logVersion]);
  const logTime = useCallback((row: LogRow) => clockMs(row.epochMs), []);
  // eslint-disable-next-line react-hooks/exhaustive-deps
  const badLog = useMemo(() => logRows.reduce((total, row) => total + (row.bad ? 1 : 0), 0), [logRows, logVersion]);

  // The log the selected action stands for: what came in during the call and, when it failed, since
  // the action before it. The failure view reads the same stretch as the log panel marks.
  const span = useMemo(() => (selected ? (selected.failed ? failureSpan(actions, selected) : callSpan(selected)) : undefined), [selected, actions]);
  const around = useMemo(
    () => (selected?.failed ? rowsIn(logRows, span) : []),
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [selected, span, logRows, logVersion],
  );
  const wrong = useMemo(() => (selected ? problems(around, appsOf(actions, selected)) : []), [around, actions, selected]);
  const onCopy = () => {
    if (!selected) return;
    const properties = entry?.device?.properties;
    const device = [entry && entry.name !== serial ? `${entry.name} (${serial})` : serial, properties?.apiLevel && `API ${properties.apiLevel}`].filter(Boolean).join(", ");
    const text = failureReport(selected, { device, test: store.label(selected.connectionId), log: wrong });
    navigator.clipboard.writeText(text).then(
      () => notify("Failure copied"),
      (error) => notify(`Could not copy: ${errorText(error)}`, true),
    );
  };

  // Once the inventory is in, a device without a screen says so instead of connecting forever.
  const unavailable = !listed || entry?.streamable ? undefined : entry ? readout(entry, 0).step : "The daemon does not list this device.";
  const attachment = entry?.owner?.attachedDevices.find((device) => device.serial === serial)?.attachedDeviceId;

  return (
    <div className="device-view">
      <DeviceHeader entry={entry} serial={serial} count={count} index={index} failures={failures} unseen={unseen.length} onUnseen={onUnseen} lost={Boolean(lost)} onFailure={onFailure} onWall={onWall} onStep={onStepDevice} />
      <Stage
        serial={serial}
        attachment={attachment}
        feed={feed}
        frames={frames}
        maxSeconds={limits?.maxSeconds ?? 120}
        unavailable={unavailable}
        view={view}
        onView={setView}
        actions={actions}
        selected={selected}
        running={running}
        marks={marks}
        onSelect={onSelect}
        onStep={onStep}
        recording={recording}
        onRecordingChanged={onRecordingChanged}
        onSaved={onSaved}
        notify={notify}
        seekRequest={seekRequest}
        onPlayhead={setPlayhead}
        onLogTick={onLogTick}
        lost={lost}
        onCopy={onCopy}
        failure={selected?.failed ? <FailureAside action={selected} around={around} problems={wrong} onPick={onPickProblem} onLog={() => setSide("log")} /> : undefined}
      />
      <div className="side">
        <div className="side-tabs" role="tablist" aria-label="Beside the screen" onKeyDown={onTabListKey}>
          <button role="tab" id="tab-actions" aria-controls="panel-actions" aria-selected={side === "actions"} tabIndex={side === "actions" ? 0 : -1} onClick={() => setSide("actions")}>
            Actions <span className="count">{actions.length}</span>
          </button>
          <button role="tab" id="tab-log" aria-controls="panel-log" aria-selected={side === "log"} tabIndex={side === "log" ? 0 : -1} onClick={() => setSide("log")}>
            Device log <span className={`count${badLog ? " bad" : ""}`} title={badLog ? `${badLog} errors` : undefined}>{badLog || logRows.length}</span>
          </button>
        </div>
        <Timeline
          actions={actions}
          visible={visible}
          filter={filter}
          onFilter={setFilter}
          marks={marks}
          running={running}
          failures={failures}
          held={Boolean(entry?.owner)}
          dropped={store.dropped}
          selected={selected}
          onSelect={onSelect}
          hidden={side !== "actions"}
          errorShown={view === "pair"}
          lostAt={lost?.at}
        />
        <LogPanel
          rows={logRows}
          version={logVersion}
          time={logTime}
          timeLabel="Host time"
          at={logAt}
          selected={logSeq}
          span={span}
          onPick={onPickLog}
          hidden={side !== "log"}
          note={feed.log.unavailable || (feed.log.dropped > 0n ? `${feed.log.dropped} older entries are no longer kept.` : undefined)}
          empty="No log yet. It is read while a test has the device attached."
        />
      </div>
    </div>
  );
}
