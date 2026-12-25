import { Fragment, type KeyboardEvent, type RefObject } from "react";
import { duration, plural } from "@parts/format";
import { api } from "./api";
import type { Act } from "./App";
import { Phase, type State, type TestItem } from "./gen/test_ui_pb";
import * as Icon from "./icons";
import { mark, WORDS, type Filter, type Group } from "./logic";

const FILTERS: [Filter, string][] = [
  ["all", "All"],
  ["failed", "Failed"],
  ["passed", "Passed"],
  ["none", "Not run"],
];

type Props = {
  state: State;
  groups: Group[];
  counts: Record<Filter, number>;
  picked: string;
  onPick: (id: string) => void;
  act: Act;
  text: string;
  onText: (text: string) => void;
  filter: Filter;
  onFilter: (filter: Filter) => void;
  search: RefObject<HTMLInputElement | null>;
};

/** Moves the focus along the rows of a list with the arrow keys. */
export function arrows(event: KeyboardEvent<HTMLElement>, rows: string): void {
  const step = event.key === "ArrowDown" ? 1 : event.key === "ArrowUp" ? -1 : 0;
  if (!step) return;
  const all = [...event.currentTarget.querySelectorAll<HTMLElement>(rows)];
  const at = all.indexOf(document.activeElement as HTMLElement);
  if (at < 0) return;
  event.preventDefault();
  const next = all[at + step];
  next?.focus();
  next?.click();
}

export function TestList({ state, groups, counts, picked, onPick, act, text, onText, filter, onFilter, search }: Props) {
  const idle = state.phase === Phase.IDLE;
  const shown = groups.reduce((sum, group) => sum + group.tests.length, 0);
  return (
    <nav className="tests" aria-label="Tests">
      <div className="find">
        <div className="field">
          <Icon.Search />
          <input ref={search} type="search" value={text} onChange={(event) => onText(event.target.value)} placeholder="Find a test" aria-label="Find a test" aria-keyshortcuts="/" />
        </div>
        <button className="icon-button" disabled={!idle} onClick={() => act(() => api.refresh({}))} title="Read the list of tests again" aria-label="Read the list of tests again">
          <Icon.Refresh />
        </button>
      </div>
      <div className="filters" role="group" aria-label="Show">
        {FILTERS.map(([key, label]) => (
          <button key={key} aria-pressed={filter === key} onClick={() => onFilter(key)}>
            {label} <span>{counts[key]}</span>
          </button>
        ))}
      </div>
      <div className="rows" onKeyDown={(event) => arrows(event, ".test-name")}>
        {state.runnerError && <Problem title="The test runner gave no result" text={state.runnerError} />}
        {state.collectErrors.map((error) => (
          <Problem key={error.file} title={`${error.file} could not be loaded`} text={error.text} />
        ))}
        {groups.map((group) => (
          <section key={group.file}>
            <div className="file">
              <h2 title={group.file}>{group.file || "Tests"}</h2>
              <button className="icon-button small run" disabled={!idle} onClick={() => act(() => api.run({ testIds: group.tests.map((test) => test.id) }))} title={`Run ${plural(group.tests.length, "test")}`} aria-label={`Run ${plural(group.tests.length, "test")}${group.file && ` of ${group.file}`}`}>
                <Icon.Play />
              </button>
            </div>
            <ul>
              {group.tests.map((test) => (
                <Row key={test.id} test={test} picked={test.id === picked} idle={idle} onPick={onPick} act={act} />
              ))}
            </ul>
          </section>
        ))}
        {!shown && state.tests.length > 0 && <p className="empty">No test matches.</p>}
        {!state.tests.length && idle && !state.runnerError && !state.collectErrors.length && <p className="empty">The runner found no tests in this project.</p>}
      </div>
    </nav>
  );
}

function Row({ test, picked, idle, onPick, act }: { test: TestItem; picked: boolean; idle: boolean; onPick: (id: string) => void; act: Act }) {
  const state = mark(test);
  return (
    <li className={picked ? "test picked" : "test"}>
      <button className="test-name" aria-current={picked || undefined} onClick={() => onPick(test.id)} title={test.id}>
        <Icon.Mark mark={state} />
        <span className="name">
          {test.group && <span className="group">{test.group} </span>}
          {/* A long name breaks after an underscore, not inside a word. */}
          {test.name.split(/(?<=_)/).map((part, index) => (
            <Fragment key={index}>
              {part}
              <wbr />
            </Fragment>
          ))}
        </span>
        <span className="sr-only">{WORDS[state]}</span>
        {test.outdated && state !== "running" && state !== "queued" && (
          <span className="old" title="A file changed after this result">
            old
          </span>
        )}
        {test.durationMs > 0n && state !== "running" && state !== "queued" && <span className="time">{duration(Number(test.durationMs) / 1000)}</span>}
      </button>
      <button
        className="icon-button small watch"
        aria-pressed={test.runOnChange}
        onClick={() => act(() => api.setRunOnChange({ testId: test.id, on: !test.runOnChange }))}
        title={test.runOnChange ? "Runs again when a file changes" : "Run again when a file changes"}
        aria-label={`Run ${test.name} again when a file changes`}
      >
        <Icon.Eye />
      </button>
      <button className="icon-button small run" disabled={!idle} onClick={() => act(() => api.run({ testIds: [test.id] }))} title="Run" aria-label={`Run ${test.name}`}>
        <Icon.Play />
      </button>
    </li>
  );
}

const Problem = ({ title, text }: { title: string; text: string }) => (
  <details className="problem">
    <summary>{title}</summary>
    <pre>{text}</pre>
  </details>
);
