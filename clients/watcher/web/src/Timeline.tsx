// The opened device's actions, newest last, one line each: where sessions began and ended, the
// call in progress, search, a failures filter, and the selected action's details under its row.

import { toJsonString } from "@bufbuild/protobuf";
import { memo, useEffect, useLayoutEffect, useMemo, useRef } from "react";
import type { Action, Running, SessionMark } from "./activity";
import { SLOW_MS } from "./fleet";
import { clock, duration } from "@parts/format";
import { LoggedEventSchema } from "./gen/event_log_pb";
import { store, useNow } from "./hooks";
import * as Icon from "./icons";
import { onListKey, reveal } from "./scroll";
import { listItems, nearestFailure, NO_FILTER, type Filter, type Item } from "./steps";
import { TestLabel } from "./TestLabel";

type Props = {
  actions: Action[];
  /** [actions] through [filter]. */
  visible: Action[];
  filter: Filter;
  onFilter: (filter: Filter) => void;
  marks: SessionMark[];
  running?: Running;
  failures: number;
  /** Whether a connection holds the device (an empty list says why it is empty). */
  held: boolean;
  dropped: bigint;
  selected?: Action;
  onSelect: (key: string | undefined) => void;
  hidden?: boolean;
  /** The stage shows the selected action's error in full: the details do not repeat it. */
  errorShown?: boolean;
  /** When the watcher or the daemon went out of reach: the running call's clock stops there. */
  lostAt?: number;
};

function TimelineView({ actions, visible, filter, onFilter, marks, running, failures, held, dropped, selected, onSelect, hidden, errorShown = false, lostAt }: Props) {
  const list = useRef<HTMLOListElement>(null);
  const following = useRef(true);
  // Sessions show in the whole list; a filtered one names each connection where it starts.
  const filtered = visible !== actions;
  const items = useMemo(() => listItems(visible, marks, !filtered), [visible, marks, filtered]);

  // A selection the filter hides is cleared, so the details never show a hidden row.
  useEffect(() => {
    if (selected && !visible.includes(selected)) onSelect(undefined);
  }, [visible, selected, onSelect]);

  // Follow the newest row while the list is scrolled to the bottom.
  useLayoutEffect(() => {
    const element = list.current;
    if (element && following.current && !selected) element.scrollTop = element.scrollHeight;
  }, [visible, running, selected, hidden]);

  // Closing the details resumes following.
  const hadSelection = useRef(false);
  useLayoutEffect(() => {
    if (hadSelection.current && !selected && list.current) {
      following.current = true;
      list.current.scrollTop = list.current.scrollHeight;
    }
    hadSelection.current = Boolean(selected);
  }, [selected]);

  useEffect(() => {
    if (!selected || hidden) return;
    reveal(list.current, list.current?.querySelector(`[data-key="${CSS.escape(selected.key)}"]`));
  }, [selected, hidden]);

  // The one row Tab reaches; the arrow keys move from there.
  const stop = selected ?? visible.at(-1);
  return (
    <section className="timeline" role="tabpanel" id="panel-actions" aria-labelledby="tab-actions" hidden={hidden}>
      <div className="side-head">
        <label className="search">
          <Icon.Search />
          <span className="sr-only">Search actions</span>
          <input type="search" placeholder="Search actions" value={filter.query} onChange={(event) => onFilter({ ...filter, query: event.target.value })} />
        </label>
        <button
          className="button filter"
          aria-pressed={filter.onlyFailures}
          disabled={!failures && !filter.onlyFailures}
          onClick={() => {
            // A step the filter would hide gives way to the failure nearest it.
            if (!filter.onlyFailures && selected && !selected.failed) onSelect(nearestFailure(actions, selected)?.key);
            onFilter({ ...filter, onlyFailures: !filter.onlyFailures });
          }}
        >
          Failures <span className={`count${failures ? " bad" : ""}`}>{failures}</span>
        </button>
      </div>
      {dropped > 0n && <p className="note">Some earlier activity was dropped before this page saw it.</p>}
      <ol
        ref={list}
        className="rows"
        aria-label="Actions on this device"
        onKeyDown={(event) => onListKey(event, "button.row")}
        onScroll={(event) => {
          const element = event.currentTarget;
          following.current = element.scrollHeight - element.scrollTop - element.clientHeight < 24;
        }}
      >
        {items.map((item) => (item.kind === "action" ? <Row key={item.key} action={item.action} selected={item.action === selected} stop={item.action === stop} errorShown={errorShown && item.action === selected} onSelect={onSelect} /> : <Separator key={item.key} item={item} />))}
        {running && !filtered && <RunningRow running={running} lostAt={lostAt} />}
        {!visible.length && !(running && !filtered) && (
          <li className="empty">
            {actions.length ? (
              <>
                No action matches.{" "}
                <button className="link" onClick={() => onFilter(NO_FILTER)}>
                  Show all
                </button>
              </>
            ) : held ? (
              "No actions yet. They appear here as the test runs."
            ) : (
              "No connection holds this device. Run a test on it and its actions appear here."
            )}
          </li>
        )}
      </ol>
    </section>
  );
}

/** Where a session began or ended, or whose actions follow. */
function Separator({ item }: { item: Exclude<Item, { kind: "action" }> }) {
  if (item.kind === "connection") {
    return (
      <li className="separator">
        <TestLabel label={store.label(item.connectionId)} />
      </li>
    );
  }
  const { mark } = item;
  const why = mark.kind === "detached" && mark.reason && mark.reason !== "detached" ? `: ${mark.reason}` : "";
  return (
    <li className="separator">
      <span>
        <TestLabel label={store.label(mark.connectionId)} /> {mark.kind === "attached" ? "attached" : "detached"}
        {why}
      </span>
      <time>{clock(mark.atEpochMs)}</time>
    </li>
  );
}

function RunningRow({ running, lostAt }: { running: Running; lostAt?: number }) {
  const now = useNow(200);
  const ms = Math.max(0, (lostAt ?? now) - running.sinceMs);
  // Most calls end before this is worth reading.
  if (ms < 300) return null;
  return (
    <li className={`row running${ms >= SLOW_MS ? " slow" : ""}`}>
      <span className="row-time">{clock(running.sinceMs)}</span>
      <Line described={running.described} />
      <span className="row-duration">{duration(ms / 1000)}</span>
    </li>
  );
}

function Line({ described }: { described: Action["described"] }) {
  return (
    <span className="row-line">
      <strong>{described.verb}</strong>
      {described.target && <span className="target">{described.target}</span>}
      {described.input && <span className="row-input">{described.input}</span>}
    </span>
  );
}

const Row = memo(function Row({ action, selected, stop, errorShown, onSelect }: { action: Action; selected: boolean; stop: boolean; errorShown: boolean; onSelect: (key: string | undefined) => void }) {
  const { described } = action;
  return (
    <li data-key={action.key}>
      <button type="button" aria-expanded={selected} aria-label={`${action.summary}, ${clock(action.event.atEpochMs)}, took ${duration(Number(action.event.durationMs) / 1000)}`} tabIndex={stop ? 0 : -1} className={`row${action.failed ? " failed" : ""}${selected ? " selected" : ""}`} onClick={() => onSelect(selected ? undefined : action.key)}>
        <span className="row-time">{clock(action.event.atEpochMs)}</span>
        <Line described={described} />
        {action.failed && <span className="outcome">{described.outcome}</span>}
        <span className="row-duration">{duration(Number(action.event.durationMs) / 1000)}</span>
      </button>
      {selected && <Details action={action} errorShown={errorShown} />}
    </li>
  );
});

/** The selected action, under its row: what the row cut short, why it failed, and the raw event. */
function Details({ action, errorShown }: { action: Action; errorShown: boolean }) {
  const { described, event } = action;
  const json = useMemo(() => toJsonString(LoggedEventSchema, event, { prettySpaces: 2 }), [event]);
  return (
    <section className="details" aria-label="Selected action">
      {action.failed && !errorShown && (
        <>
          <p className="outcome-line">
            <Icon.Alert /> <span>{described.detail || described.outcome}</span>
          </p>
          {described.why.length > 0 && (
            <ul className="why" aria-label="Why it failed">
              {described.why.map((line, i) => (
                <li key={i}>{line}</li>
              ))}
            </ul>
          )}
        </>
      )}
      <dl>
        {described.target && (
          <>
            <dt>Target</dt>
            <dd className="target">{described.target}</dd>
          </>
        )}
        {described.input && (
          <>
            <dt>Input</dt>
            <dd>{described.input}</dd>
          </>
        )}
        <dt>By</dt>
        <dd>{store.label(action.connectionId)}</dd>
      </dl>
      <details>
        <summary>Raw event</summary>
        <pre>{json}</pre>
      </details>
    </section>
  );
}

/** Re-renders only when its device's actions or the selection change, not on every page tick. */
export const Timeline = memo(TimelineView);
