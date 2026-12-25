import { useMemo, useRef, useEffect } from "react";
import { ago, duration } from "@parts/format";
import { AccessContext, type Access } from "@run/access";
import { useLoaded, useNow } from "@run/hooks";
import * as Icon from "@run/icons";
import { outcomeMark, WORDS } from "@run/logic";
import { latestOf, logRow, stepsOf, type Run } from "@run/run";
import { RunView } from "@run/RunView";
import { api, errorText } from "./api";
import type { Act } from "./App";
import { Phase, type Attempt, type State, type TestItem } from "./gen/test_ui_pb";
import { useAttempt } from "./hooks";
import { mark } from "./logic";

/** The run of an attempt: the daemon's calls and screens, put together as the saved file does it. */
function runOf(attempt: Attempt): Run {
  const kept = attempt.screens.map(({ info, displayWidth, displayHeight, gone }) => ({ info: info!, displayWidth, displayHeight, gone: gone ? "No longer kept" : "" }));
  return { ...attempt, steps: stepsOf(attempt.calls, attempt.runningCalls, kept), latest: latestOf(kept) };
}

/** What the view reads piece by piece, from the back end. */
const accessTo = (testId: string): Access => ({
  picture: (evidenceId) => `/pictures/${encodeURIComponent(evidenceId)}`,
  screen: async (evidenceId, signal) => (await api.getScreen({ evidenceId }, { signal })).screen,
  source: async (file, signal) => {
    const { text, changed } = await api.getSource({ testId, file }, { signal });
    return { parts: [{ firstLine: 1, text }], changed };
  },
  log: async ({ from, until }, onlyApps, signal) => {
    const { entries, serials, issues, cut } = await api.getLog({ testId, fromEpochMs: from, untilEpochMs: until, onlyApps }, { signal });
    return { rows: entries.flatMap((entry) => logRow(entry, serials[entry.sourceId] ?? "") ?? []), issues, cut };
  },
  errorText,
});

const NO_SCREENS = "No screens were kept. Write the package of your app in “Keep screens of” at the top, then run the test again.";

export function TestView({ state, item, act }: { state: State; item: TestItem; act: Act }) {
  const { value: attempt, error } = useAttempt(item.id);
  const run = useMemo(() => attempt && runOf(attempt), [attempt]);
  const access = useMemo(() => accessTo(item.id), [item.id]);
  return (
    <AccessContext value={access}>
      <RunView
        title={<Title state={state} item={item} run={run} external={attempt?.external ?? false} savable={attempt?.savable ?? false} act={act} />}
        run={run}
        error={error}
        place={item}
        apps={state.apps}
        screenless={state.apps.length ? "No screen was kept around this call." : NO_SCREENS}
        output={<Output state={state} />}
      />
    </AccessContext>
  );
}

function Title({ state, item, run, external, savable, act }: { state: State; item: TestItem; run?: Run; external: boolean; savable: boolean; act: Act }) {
  const shown = run?.running ? "running" : mark(item);
  const now = useNow(run?.running ?? false);
  const seconds = run?.running ? Math.max(0, now - Number(run.startedAtEpochMs)) / 1000 : Number(item.durationMs) / 1000;
  return (
    <div className="title">
      <Icon.Mark mark={shown} />
      <h2>{item.name}</h2>
      <p>
        {WORDS[shown]}
        {shown !== "none" && shown !== "queued" && seconds > 0 && (run?.running ? ` for ${duration(seconds)}` : ` in ${duration(seconds)}`)}
        {item.finishedAtEpochMs > 0n && !run?.running && shown !== "queued" && `, ${ago(item.finishedAtEpochMs, Date.now())}`}
        {external && ", started outside tap-test"}
        {run && run.serials.length > 0 && ` on ${run.serials.join(", ")}`}
        {item.outdated && shown !== "running" && shown !== "queued" && ". A file changed since."}
      </p>
      <span className="spacer" />
      <Save run={run} savable={savable} />
      <button className="button" disabled={state.phase !== Phase.IDLE} onClick={() => act(() => api.run({ testIds: [item.id] }))} aria-keyshortcuts="r">
        <Icon.Play /> {outcomeMark(item.outcome) === "none" ? "Run" : "Run again"}
      </button>
    </div>
  );
}

/** A link, not a script: the browser saves what the back end sends, and says so when it fails. */
function Save({ run, savable }: { run?: Run; savable: boolean }) {
  if (!run?.id) return null;
  if (!savable) {
    const why = run.running ? "The test still runs" : "The server knows nothing of this run: the test used no device, or the server cannot be reached";
    return (
      <button className="button" disabled title={why}>
        <Icon.Save /> Save as file
      </button>
    );
  }
  return (
    <a className="button" href={`/files/${encodeURIComponent(run.id)}`} download title="One HTML file that shows this run in any browser, without Tap. Its pictures can show passwords: look before you share it.">
      <Icon.Save /> Save as file
    </a>
  );
}

function Output({ state }: { state: State }) {
  const going = state.phase === Phase.RUNNING || state.phase === Phase.STOPPING || state.phase === Phase.COLLECTING;
  const second = Math.floor(useNow(going) / 1000);
  const { value, error } = useLoaded(`${state.run?.startedAtEpochMs}/${state.phase}/${going ? second : ""}`, (signal) => api.getOutput({}, { signal }));
  const last = useRef(value);
  if (value) last.current = value;
  const shown = last.current;
  const end = useRef<HTMLPreElement>(null);
  useEffect(() => {
    if (going) end.current?.scrollIntoView({ block: "end" });
  }, [going, shown?.text]);
  if (error) return <p className="empty">{error}</p>;
  if (!shown?.text) return <p className="empty">The runner has printed nothing yet.</p>;
  return (
    <>
      {shown.cut && <p className="note">The beginning is no longer kept.</p>}
      <pre ref={end} className="output">
        {shown.text}
      </pre>
    </>
  );
}
