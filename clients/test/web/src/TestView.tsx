import { useEffect, useRef, useState } from "react";
import { describe, failed as callFailed } from "@parts/describe";
import { ago, duration } from "@parts/format";
import { api } from "./api";
import type { Act } from "./App";
import { Details, type Tab } from "./Details";
import { Phase, type Attempt, type Screen, type State, type Step, type TestItem } from "./gen/test_ui_pb";
import { useAttempt, useNow } from "./hooks";
import * as Icon from "./icons";
import { failureLine, mark, openingStep, outcomeMark, withoutPackage, WORDS } from "./logic";
import { pictureUrl, Screens } from "./Screens";
import { arrows } from "./TestList";

/** An element chosen on a screen: which screen, and its place in that screen's list. */
export type Chosen = { evidenceId: string; node: number };

export function TestView({ state, item, act }: { state: State; item: TestItem; act: Act }) {
  const { value: attempt, error } = useAttempt(item.id);
  // The step someone chose, for that run only; without one the page follows the run.
  const [held, setHeld] = useState<{ attempt: string; at: number }>();
  const [chosen, setChosen] = useState<Chosen>();
  const [tab, setTab] = useState<Tab>("code");
  const steps = attempt?.steps ?? [];
  const at = attempt ? (held?.attempt === attempt.id && held.at < steps.length ? held.at : openingStep(attempt)) : -1;
  const step = steps[at] as Step | undefined;

  const choose = (next: number) => {
    if (attempt && next >= 0 && next < steps.length) setHeld({ attempt: attempt.id, at: next });
  };
  const chooser = useRef({ choose, at });
  chooser.current = { choose, at };
  useEffect(() => {
    const onKey = (event: KeyboardEvent) => {
      if (event.ctrlKey || event.metaKey || event.altKey || (event.target as HTMLElement).closest("input, textarea, select, [role=tablist]")) return;
      const by = event.key === "ArrowLeft" ? -1 : event.key === "ArrowRight" ? 1 : 0;
      if (by) chooser.current.choose(chooser.current.at + by);
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, []);

  const pickElement = (next: Chosen) => {
    setChosen(next);
    setTab("elements");
  };

  return (
    <main className="view">
      <Title state={state} item={item} attempt={attempt} act={act} />
      {attempt?.failure && (
        <button className="failure" onClick={() => setTab("error")}>
          <strong>{attempt.failure.type || "Failed"}</strong> <span>{failureLine(attempt)}</span>
        </button>
      )}
      {steps.length > 0 && <Strip steps={steps} at={at} onChoose={choose} />}
      <div className="panes">
        <Steps attempt={attempt} error={error} at={at} onChoose={choose} following={held?.attempt !== attempt?.id} onFollow={() => setHeld(undefined)} />
        <Screens attempt={attempt} step={step} apps={state.apps} chosen={chosen} onChoose={pickElement} />
        <Details state={state} item={item} attempt={attempt} at={at} tab={tab} onTab={setTab} chosen={chosen} onChoose={setChosen} />
      </div>
    </main>
  );
}

function Title({ state, item, attempt, act }: { state: State; item: TestItem; attempt?: Attempt; act: Act }) {
  const shown = attempt?.running ? "running" : mark(item);
  const now = useNow(attempt?.running ?? false);
  const seconds = attempt?.running ? Math.max(0, now - Number(attempt.startedAtEpochMs)) / 1000 : Number(item.durationMs) / 1000;
  return (
    <div className="title">
      <Icon.Mark mark={shown} />
      <h2>{item.name}</h2>
      <p>
        {WORDS[shown]}
        {shown !== "none" && shown !== "queued" && seconds > 0 && (attempt?.running ? ` for ${duration(seconds)}` : ` in ${duration(seconds)}`)}
        {item.finishedAtEpochMs > 0n && !attempt?.running && shown !== "queued" && `, ${ago(item.finishedAtEpochMs, Date.now())}`}
        {attempt?.external && ", started outside tap-test"}
        {attempt && attempt.serials.length > 0 && ` on ${attempt.serials.join(", ")}`}
        {item.outdated && shown !== "running" && shown !== "queued" && ". A file changed since."}
      </p>
      <span className="spacer" />
      <button className="button" disabled={state.phase !== Phase.IDLE} onClick={() => act(() => api.run({ testIds: [item.id] }))} aria-keyshortcuts="r">
        <Icon.Play /> {outcomeMark(item.outcome) === "none" ? "Run" : "Run again"}
      </button>
    </div>
  );
}

function Steps({ attempt, error, at, onChoose, following, onFollow }: { attempt?: Attempt; error: string; at: number; onChoose: (at: number) => void; following: boolean; onFollow: () => void }) {
  const current = useRef<HTMLButtonElement>(null);
  useEffect(() => {
    // In braces: newer browsers return a promise here, which React would take for a clean-up.
    current.current?.scrollIntoView({ block: "nearest" });
  }, [at, attempt?.id]);
  const several = (attempt?.serials.length ?? 0) > 1;
  return (
    <section className="steps" aria-label="Steps" onKeyDown={(event) => arrows(event, "button.step")}>
      {!attempt?.steps.length && <p className="empty">{stepless(attempt, error)}</p>}
      <ol>
        {attempt?.steps.map((step, index) => {
          const event = step.event!;
          const said = describe(event);
          const bad = callFailed(event);
          const named = event.step && event.step !== attempt.steps[index - 1]?.event?.step;
          return (
            <li key={`${event.serial}/${event.attachedDeviceId}/${event.seq}/${index}`}>
              {named && <h3>{event.step}</h3>}
              <button ref={index === at ? current : undefined} className={bad ? "step bad-step" : "step"} aria-current={index === at || undefined} onClick={() => onChoose(index)}>
                <span className="number">{index + 1}</span>
                <span className="what">
                  <span>
                    {said.verb} {said.target && <code>{withoutPackage(said.target)}</code>}
                  </span>
                  {said.input && <code className="input">{said.input}</code>}
                  {event.result !== undefined && <code className="input">{event.result}</code>}
                  {bad && <span className="outcome">{said.outcome.replaceAll("_", " ").toLowerCase()}</span>}
                  {several && <span className="serial">{event.serial}</span>}
                </span>
                <span className="time">{step.running ? "running" : duration(Number(event.durationMs) / 1000)}</span>
              </button>
            </li>
          );
        })}
      </ol>
      {attempt?.running && !following && (
        <button className="button follow" onClick={onFollow}>
          Follow the run
        </button>
      )}
    </section>
  );
}

function stepless(attempt: Attempt | undefined, error: string): string {
  if (error) return error;
  if (!attempt) return "";
  if (!attempt.id) return "This test has not run yet.";
  if (attempt.running) return "Waiting for the first call to Tap.";
  return "No steps to show. The test made no call to Tap, or nobody told the server that the calls were this test's.";
}

/** The run as small pictures, one for each new screen. */
function Strip({ steps, at, onChoose }: { steps: Step[]; at: number; onChoose: (at: number) => void }) {
  const frames: { screen: Screen; first: number }[] = [];
  steps.forEach((step, index) => {
    const screen = [step.after, step.before].find((held) => held && held.width > 0);
    if (screen && frames.at(-1)?.screen.evidenceId !== screen.evidenceId) frames.push({ screen, first: index });
  });
  if (frames.length < 2) return null;
  const current = frames.findLastIndex((frame) => frame.first <= at);
  return (
    <div className="strip" role="group" aria-label="Screens of the run">
      {frames.map((frame, index) => (
        <button key={`${frame.screen.evidenceId}/${frame.first}`} aria-current={index === current || undefined} aria-label={`Step ${frame.first + 1}`} onClick={() => onChoose(frame.first)}>
          <img src={pictureUrl(frame.screen.evidenceId)} alt="" loading="lazy" style={{ aspectRatio: `${frame.screen.width} / ${frame.screen.height}` }} />
          <span>{frame.first + 1}</span>
        </button>
      ))}
    </div>
  );
}
