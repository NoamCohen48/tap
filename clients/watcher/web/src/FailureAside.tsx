// Beside a failed action's pictures: why it failed, and what the device logged around it.

import type { Action } from "./activity";
import { clockMs, plural } from "@parts/format";
import * as Icon from "./icons";
import type { Problem } from "./failure";
import type { LogRow } from "./log";

/** Lines shown; the ones nearest the failure when there are more. */
const SHOWN = 40;

type Props = {
  action: Action;
  /** Everything logged from the action before it until just after it ended. */
  around: LogRow[];
  /** The warnings, errors, markers and gaps among [around]. */
  problems: Problem[];
  /** Shows the entry in the device log, and the screen when it was logged. */
  onPick: (row: LogRow) => void;
  /** Opens the device log, at the failed call. */
  onLog: () => void;
};

export function FailureAside({ action, around, problems, onPick, onLog }: Props) {
  const { why } = action.described;
  const own = problems.filter((problem) => problem.own);
  const others = problems.filter((problem) => !problem.own);
  return (
    <aside className="failure" aria-label="Why it failed">
      {why.length > 0 && (
        <section>
          <h4>Why</h4>
          <ul className="why">
            {why.map((line, index) => (
              <li key={index}>{line}</li>
            ))}
          </ul>
        </section>
      )}
      <section>
        <h4>
          Device log <span className="count">{own.length ? plural(own.length, "problem") : ""}</span>
          <button className="link" onClick={onLog}>
            Open log
          </button>
        </h4>
        {own.length > 0 ? (
          <ProblemList problems={own} onPick={onPick} />
        ) : (
          <p className="hint-line">
            {!around.length ? "The device log has nothing from around it." : others.length ? "The app logged no warnings or errors around it." : `No warnings or errors among the ${plural(around.length, "entry", "entries")} around it.`}
          </p>
        )}
        {others.length > 0 && (
          <details className="failure-others" key={action.key}>
            <summary>{plural(others.length, "problem")} from other processes</summary>
            <ProblemList problems={others} onPick={onPick} />
          </details>
        )}
      </section>
    </aside>
  );
}

function ProblemList({ problems, onPick }: Pick<Props, "problems" | "onPick">) {
  const shown = problems.slice(-SHOWN);
  return (
    <>
      {problems.length > shown.length && <p className="hint-line">The last {shown.length} before it failed.</p>}
      <ul className="failure-log">
        {shown.map(({ row, text, rows }) => (
          <li key={String(row.seq)}>
            <button className={`${row.kind}-row${row.bad ? " bad" : ""}`} onClick={() => onPick(row)} title="Show it in the device log, and the screen at that moment">
              <span className="failure-log-head">
                <time>{clockMs(row.epochMs)}</time>
                <b>{row.kind === "line" ? `${row.level}/${row.tag}` : row.kind === "marker" ? "Marker" : <Icon.Alert />}</b>
                {rows > 1 && <small>{rows} lines</small>}
              </span>
              <span className="failure-log-text">{text}</span>
            </button>
          </li>
        ))}
      </ul>
    </>
  );
}
