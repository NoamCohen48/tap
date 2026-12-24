// A device log: one line per entry (only the rows on screen are rendered), a search box and a
// minimum priority, the full text of the picked entry, and a line at the video's position.
// Picking an entry asks the owner to show the video at that moment.

import { useEffect, useLayoutEffect, useMemo, useRef, useState } from "react";
import { LogPriority } from "./gen/device_log_pb";
import { inSpan, type LogSpan } from "./failure";
import * as Icon from "./icons";
import { filtered, indexAtSeq, type LogRow } from "./log";
import { onListKey } from "./scroll";

const ROW_PX = 22;
/** A warning or an error too long for one line gets a second. */
const TALL_PX = 44;
/** A character of the 12 px monospace rows, and what a row spends on anything but its text. */
const CHAR_PX = 7.23;
const ROW_CHROME_PX = 24 + 14 + 3 * 8;
const OVERSCAN = 12;

const PRIORITIES: [LogPriority, string][] = [
  [LogPriority.UNSPECIFIED, "All levels"],
  [LogPriority.DEBUG, "Debug +"],
  [LogPriority.INFO, "Info +"],
  [LogPriority.WARN, "Warn +"],
  [LogPriority.ERROR, "Error +"],
];

type Props = {
  rows: LogRow[];
  /** Bumped when [rows] changed in place. */
  version: number;
  /** The text of a row's time column, and what that time is. */
  time: (row: LogRow) => string;
  timeLabel: string;
  /** The seq of the last entry at or before the video's position (0 before them all);
   * undefined while the video is live, when the list follows the newest entry instead. */
  at?: bigint;
  selected?: bigint;
  /** The selected action, from its call to its reply: the rows logged meanwhile are marked. */
  span?: LogSpan;
  onPick: (row: LogRow | undefined) => void;
  /** Shown instead of the list while there are no rows. */
  empty: string;
  /** A line above the list (what is missing and why). */
  note?: string;
  hidden?: boolean;
};

export function LogPanel({ rows, version, time, timeLabel, at, selected, span, onPick, empty, note, hidden }: Props) {
  const [query, setQuery] = useState("");
  const [minPriority, setMinPriority] = useState(LogPriority.UNSPECIFIED);
  const box = useRef<HTMLDivElement>(null);
  const [view, setView] = useState({ top: 0, height: 0, width: 0 });
  const following = useRef(true);

  // eslint-disable-next-line react-hooks/exhaustive-deps
  const visible = useMemo(() => filtered(rows, { query, minPriority }), [rows, version, query, minPriority]);
  const picked = useMemo(() => (selected === undefined ? undefined : visible.find((row) => row.seq === selected)), [visible, selected]);
  const head = at === undefined ? -1 : indexAtSeq(visible, at);

  // Where each row starts, and after the last one where the list ends.
  const tops = useMemo(() => {
    const fits = (view.width - ROW_CHROME_PX) / CHAR_PX - (visible.length ? time(visible[0]).length : 0);
    const starts = new Array<number>(visible.length + 1);
    let top = 0;
    visible.forEach((row, index) => {
      starts[index] = top;
      top += row.kind === "line" && row.priority >= LogPriority.WARN && row.tag.length + 1 + row.text.length > fits ? TALL_PX : ROW_PX;
    });
    starts[visible.length] = top;
    return starts;
    // version: [visible] may be [rows] itself, changed in place.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [visible, version, view.width, time]);
  const end = tops[visible.length];

  // The list's height changes with the window, the details and the tab.
  useEffect(() => {
    const element = box.current;
    if (!element) return;
    const observer = new ResizeObserver(() => setView((current) => ({ ...current, height: element.clientHeight, width: element.clientWidth })));
    observer.observe(element);
    return () => observer.disconnect();
  }, []);

  // Live: stay on the newest entry while the list is scrolled to the bottom.
  useLayoutEffect(() => {
    const element = box.current;
    if (element && at === undefined && following.current && !hidden) element.scrollTop = element.scrollHeight;
  }, [visible, at, hidden, view.height, end]);

  // Away from live: keep the video's position in view as it moves.
  useLayoutEffect(() => {
    const element = box.current;
    if (!element || at === undefined || hidden) return;
    const top = tops[Math.max(0, head)] ?? 0;
    if (top < element.scrollTop || top + TALL_PX > element.scrollTop + element.clientHeight) {
      element.scrollTop = Math.max(0, top - element.clientHeight / 2);
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [head, at === undefined, hidden]);

  const from = Math.max(0, rowFrom(tops, view.top) - OVERSCAN);
  const to = Math.min(visible.length, rowFrom(tops, view.top + view.height) + 1 + OVERSCAN);
  const rendered = visible.slice(from, to);
  // The one row Tab reaches; the arrow keys move from there.
  const pickedAt = picked ? visible.indexOf(picked) : -1;
  const stop = [pickedAt, head].find((index) => index >= from && index < to) ?? rowFrom(tops, view.top + view.height - ROW_PX);
  /** Home and End reach past the rows that are rendered. */
  const jump = (last: boolean) => {
    const element = box.current;
    if (!element) return;
    element.scrollTop = last ? element.scrollHeight : 0;
    setTimeout(() => {
      const buttons = element.querySelectorAll<HTMLElement>(".log-row");
      buttons[last ? buttons.length - 1 : 0]?.focus({ preventScroll: true });
    }, 50);
  };

  return (
    <section className="log" role="tabpanel" id="panel-log" aria-labelledby="tab-log" hidden={hidden}>
      <div className="side-head">
        <label className="search">
          <Icon.Search />
          <span className="sr-only">Search the log</span>
          <input type="search" placeholder="Search the log" value={query} onChange={(event) => setQuery(event.target.value)} />
        </label>
        <label className="level">
          <span className="sr-only">Minimum priority</span>
          <select value={minPriority} onChange={(event) => setMinPriority(Number(event.target.value))}>
            {PRIORITIES.map(([value, label]) => (
              <option key={value} value={value}>
                {label}
              </option>
            ))}
          </select>
        </label>
      </div>
      {note && <p className="note">{note}</p>}
      <div
        ref={box}
        className="log-rows"
        onScroll={(event) => {
          const element = event.currentTarget;
          following.current = element.scrollHeight - element.scrollTop - element.clientHeight < ROW_PX;
          setView({ top: element.scrollTop, height: element.clientHeight, width: element.clientWidth });
        }}
      >
        {visible.length ? (
          <ol
            style={{ height: end }}
            aria-label="Log entries"
            onKeyDown={(event) => {
              if ((event.key === "Home" || event.key === "End") && !event.ctrlKey && !event.altKey && !event.metaKey) {
                event.preventDefault();
                jump(event.key === "End");
              } else onListKey(event, ".log-row");
            }}
          >
            {rendered.map((row, offset) => {
              const index = from + offset;
              const height = tops[index + 1] - tops[index];
              return (
                <li key={String(row.seq)} style={{ top: tops[index], height }}>
                  <button
                    className={`log-row ${row.kind}${row.bad ? " bad" : ""}${row.priority === LogPriority.WARN ? " warn" : ""}${row.seq === selected ? " selected" : ""}${index === head ? " head" : ""}${height > ROW_PX ? " tall" : ""}${inSpan(row, span) ? " in-span" : ""}`}
                    tabIndex={index === stop ? 0 : -1}
                    aria-current={index === head ? "true" : undefined}
                    title={row.text}
                    onClick={() => onPick(row.seq === selected ? undefined : row)}
                  >
                    <span className="log-time">{time(row)}</span>
                    <span className="log-level">{row.kind === "line" ? row.level : row.kind === "marker" ? <Icon.Flag /> : row.kind === "action" ? <Icon.ChevronRight /> : <Icon.Alert />}</span>
                    <span className="log-text">
                      {row.tag && <span className="log-tag">{row.tag}</span>}
                      {row.text}
                    </span>
                  </button>
                </li>
              );
            })}
          </ol>
        ) : (
          <p className="empty">{rows.length ? "No entry matches." : empty}</p>
        )}
      </div>
      <p className="side-foot">
        {visible.length === rows.length ? `${rows.length} entries` : `${visible.length} of ${rows.length} entries`}. Pick one to see the screen at that moment.
      </p>
      {picked && <Entry row={picked} time={time(picked)} timeLabel={timeLabel} onClose={() => onPick(undefined)} />}
    </section>
  );
}

/** The row at height [y]: the last one that starts at or above it. */
function rowFrom(tops: number[], y: number): number {
  let low = 0;
  let high = Math.max(0, tops.length - 2);
  while (low < high) {
    const middle = (low + high + 1) >> 1;
    if (tops[middle] <= y) low = middle;
    else high = middle - 1;
  }
  return low;
}

function Entry({ row, time, timeLabel, onClose }: { row: LogRow; time: string; timeLabel: string; onClose: () => void }) {
  const line = row.entry.kind.case === "line" ? row.entry.kind.value : undefined;
  return (
    <section className="details" aria-label="Selected log entry">
      <header>
        <h3>{row.kind === "line" ? `${row.level}/${row.tag}` : row.kind === "marker" ? "Marker" : row.kind === "action" ? "Tap action" : "Gap"}</h3>
        <button className="icon-button" aria-label="Close" onClick={onClose}>
          <Icon.Close />
        </button>
      </header>
      <pre className="log-message">{row.text}</pre>
      <dl>
        <dt>{timeLabel}</dt>
        <dd>{time}</dd>
        {line && (
          <>
            <dt>Process</dt>
            <dd>
              pid {line.pid} · tid {line.tid}
              {line.uid !== undefined && ` · uid ${line.uid}`}
            </dd>
            <dt>Device time</dt>
            <dd>{new Date(Number(line.deviceTimeMs)).toLocaleTimeString([], { hour12: false })}</dd>
          </>
        )}
      </dl>
    </section>
  );
}
