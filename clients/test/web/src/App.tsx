import { useCallback, useEffect, useRef, useState } from "react";
import { duration, plural } from "@parts/format";
import { api, errorText } from "./api";
import { Phase, type State } from "./gen/test_ui_pb";
import { useNow } from "@run/hooks";
import { useProject } from "./hooks";
import * as Icon from "@run/icons";
import { counts, grouped, mark, opened, type Filter } from "./logic";
import { TestList } from "./TestList";
import { TestView } from "./TestView";

/** Asks the back end for something; what it refuses is shown until the next request. */
export type Act = (request: () => Promise<unknown>) => void;

const fromHash = () => {
  try {
    return decodeURIComponent(window.location.hash.slice(1));
  } catch {
    return "";
  }
};

export function App() {
  const { value: state, error, denied } = useProject();
  const [picked, setPicked] = useState(fromHash);
  const [followed, setFollowed] = useState("");
  const [text, setText] = useState("");
  const [filter, setFilter] = useState<Filter>("all");
  const [refused, setRefused] = useState("");
  const search = useRef<HTMLInputElement>(null);

  const act = useCallback<Act>((request) => {
    setRefused("");
    request().catch((failure) => setRefused(errorText(failure)));
  }, []);
  const pick = useCallback((id: string) => {
    setPicked(id);
    window.history.replaceState(null, "", `#${encodeURIComponent(id)}`);
  }, []);

  const tests = state?.tests ?? [];
  const item = opened(tests, picked, followed);

  useEffect(() => {
    document.title = state?.project ? `${state.project} · tap-test` : "tap-test";
  }, [state?.project]);
  useEffect(() => {
    const onHash = () => setPicked(fromHash());
    window.addEventListener("hashchange", onHash);
    return () => window.removeEventListener("hashchange", onHash);
  }, []);

  // Between two tests nothing runs: stay on the one that ran.
  const running = tests.find((test) => mark(test) === "running")?.id;
  useEffect(() => {
    if (running) setFollowed(running);
  }, [running]);

  const idle = state?.phase === Phase.IDLE;
  useEffect(() => {
    const onKey = (event: KeyboardEvent) => {
      if (event.ctrlKey || event.metaKey || event.altKey || (event.target as HTMLElement).closest("input, textarea, select")) return;
      if (event.key === "/") {
        event.preventDefault();
        search.current?.focus();
      } else if (event.key === "r" && item && idle) act(() => api.run({ testIds: [item.id] }));
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [act, idle, item]);

  if (denied) return <Notice title="This page has no access">Open the address that tap-test printed in the terminal. It works for one launch only.</Notice>;
  if (!state) return <Notice title={error ? "No connection to tap-test" : "Opening the project"}>{error ? `${error}. The page tries again by itself; check that tap-test still runs in the terminal.` : "One moment."}</Notice>;

  return (
    <div className="app">
      <Header state={state} act={act} />
      {(refused || error || state.daemonError) && (
        <div className="banner" role="alert">
          <Icon.Alert />
          <span>{refused || (error ? `Lost the connection to tap-test: ${error}` : `No connection to the Tap daemon, so no steps or screens: ${state.daemonError}`)}</span>
          {refused && (
            <button className="plain" onClick={() => setRefused("")} aria-label="Dismiss">
              <Icon.Close />
            </button>
          )}
        </div>
      )}
      <div className="columns">
        <TestList state={state} groups={grouped(tests, text, filter)} counts={counts(tests)} picked={item?.id ?? ""} onPick={pick} act={act} text={text} onText={setText} filter={filter} onFilter={setFilter} search={search} />
        {item ? (
          <TestView key={item.id} state={state} item={item} act={act} />
        ) : (
          <main className="welcome">
            <p>{tests.length ? "Choose a test, or run them all, to see the steps, the screens and the code." : state.phase === Phase.COLLECTING ? "Reading the list of tests." : "No tests found."}</p>
          </main>
        )}
      </div>
    </div>
  );
}

const Notice = ({ title, children }: { title: string; children: string }) => (
  <main className="notice">
    <Icon.Logo />
    <h1>{title}</h1>
    <p>{children}</p>
  </main>
);

function Header({ state, act }: { state: State; act: Act }) {
  const running = state.phase === Phase.RUNNING || state.phase === Phase.STOPPING;
  const failed = state.tests.filter((test) => counts([test]).failed);
  return (
    <header className="top">
      <div className="brand">
        <Icon.Logo />
        <h1 title={state.projectDir}>{state.project}</h1>
      </div>
      {running ? (
        <button className="button stop" disabled={state.phase === Phase.STOPPING} onClick={() => act(() => api.stop({}))}>
          <Icon.Stop /> {state.phase === Phase.STOPPING ? "Stopping" : "Stop"}
        </button>
      ) : (
        <button className="button primary" disabled={state.phase !== Phase.IDLE || !state.tests.length} onClick={() => act(() => api.run({}))}>
          <Icon.Play /> Run all
        </button>
      )}
      <button className="button" disabled={running || state.phase !== Phase.IDLE || !failed.length} onClick={() => act(() => api.run({ testIds: failed.map((test) => test.id) }))}>
        Run failed
      </button>
      <label className="switch" title="Runs every test again when a file of the project changes">
        <input type="checkbox" checked={state.runAllOnChange} onChange={(event) => act(() => api.setRunOnChange({ testId: "", on: event.target.checked }))} />
        Run all on change
      </label>
      <RunLine state={state} />
      <Apps apps={state.apps} act={act} />
    </header>
  );
}

function RunLine({ state }: { state: State }) {
  const run = state.run;
  const going = run !== undefined && run.finishedAtEpochMs === undefined;
  const now = useNow(going);
  const [copied, setCopied] = useState(false);
  if (state.phase === Phase.COLLECTING) return <span className="run-line">Reading the list of tests</span>;
  if (!run) return null;
  const seconds = Math.max(0, (going ? now : Number(run.finishedAtEpochMs)) - Number(run.startedAtEpochMs)) / 1000;
  const copy = () =>
    navigator.clipboard.writeText(run.command).then(() => {
      setCopied(true);
      setTimeout(() => setCopied(false), 1500);
    });
  return (
    <span className="run-line">
      <span>
        {run.stopped ? "Stopped a run of" : going ? "Running" : "Ran"} {plural(run.selected, "test")}
        {run.onChange && " after a change"} {run.stopped ? "after" : going ? "for" : "in"} {duration(seconds)}
      </span>
      <button className="plain" onClick={copy} title={run.command}>
        {copied ? <Icon.Check /> : <Icon.Copy />} {copied ? "Copied" : "Copy command"}
      </button>
    </span>
  );
}

/** The packages whose screens are kept. Without one, a run shows steps but few screens. */
function Apps({ apps, act }: { apps: string[]; act: Act }) {
  const known = apps.join(", ");
  const [text, setText] = useState(known);
  useEffect(() => setText(known), [known]);
  const next = text.split(/[\s,]+/).filter(Boolean);
  const changed = next.join(", ") !== known;
  return (
    <form
      className="apps"
      onSubmit={(event) => {
        event.preventDefault();
        act(() => api.setApps({ apps: next }));
      }}
    >
      <label htmlFor="apps">Keep screens of</label>
      <input id="apps" value={text} onChange={(event) => setText(event.target.value)} placeholder="com.example.app" spellCheck={false} autoComplete="off" size={Math.min(40, Math.max(18, text.length))} />
      {changed && <button className="button">Save</button>}
    </form>
  );
}
