import { useEffect, useRef, useState, type ReactNode } from "react";
import { describe, failed as callFailed } from "@parts/describe";
import { duration } from "@parts/format";
import { useAccess } from "./access";
import { arrows } from "./arrows";
import { Details, type Tab } from "./Details";
import { failureLine, openingStep, withoutPackage } from "./logic";
import type { Run, Screen, Step } from "./run";
import { Screens } from "./Screens";

/** An element chosen on a screen: which screen, and its place in that screen's list. */
export type Chosen = { evidenceId: string; node: number };

export type Props = {
  title: ReactNode;
  /** Undefined until it is known; one without an id has not run. */
  run?: Run;
  error?: string;
  /** Where the test is written, for a run without a step to show. */
  place: { file: string; line: number };
  /** The apps whose log lines are told apart from the others. */
  apps: string[];
  /** What to say when a run kept no screens. */
  screenless: string;
  /** What the runner printed; without it there is no such tab. */
  output?: ReactNode;
};

/** One run of one test: its steps, the screens around the chosen one, and its code, log and error. */
export function RunView({ title, run, error = "", place, apps, screenless, output }: Props) {
  // The step someone chose, for that run only; without one the view follows the run.
  const [held, setHeld] = useState<{ run: string; at: number }>();
  const [chosen, setChosen] = useState<Chosen>();
  const [tab, setTab] = useState<Tab>("code");
  const steps = run?.steps ?? [];
  const at = run ? (held?.run === run.id && held.at < steps.length ? held.at : openingStep(run)) : -1;
  const step = steps[at] as Step | undefined;

  const choose = (next: number) => {
    if (run && next >= 0 && next < steps.length) setHeld({ run: run.id, at: next });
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
      {title}
      {run?.failure && (
        <button className="failure" onClick={() => setTab("error")}>
          <strong>{run.failure.type || "Failed"}</strong> <span>{failureLine(run)}</span>
        </button>
      )}
      {steps.length > 0 && <Strip steps={steps} at={at} onChoose={choose} />}
      <div className="panes">
        <Steps run={run} error={error} at={at} onChoose={choose} following={held?.run !== run?.id} onFollow={() => setHeld(undefined)} />
        <Screens run={run} step={step} screenless={screenless} chosen={chosen} onChoose={pickElement} />
        <Details run={run} at={at} place={place} apps={apps} output={output} tab={tab} onTab={setTab} chosen={chosen} onChoose={setChosen} />
      </div>
    </main>
  );
}

function Steps({ run, error, at, onChoose, following, onFollow }: { run?: Run; error: string; at: number; onChoose: (at: number) => void; following: boolean; onFollow: () => void }) {
  const current = useRef<HTMLButtonElement>(null);
  useEffect(() => {
    // In braces: newer browsers return a promise here, which React would take for a clean-up.
    current.current?.scrollIntoView({ block: "nearest" });
  }, [at, run?.id]);
  const several = (run?.serials.length ?? 0) > 1;
  return (
    <section className="steps" aria-label="Steps" onKeyDown={(event) => arrows(event, "button.step")}>
      {!run?.steps.length && <p className="empty">{stepless(run, error)}</p>}
      <ol>
        {run?.steps.map((step, index) => {
          const event = step.event;
          const said = describe(event);
          const bad = callFailed(event);
          const named = event.step && event.step !== run.steps[index - 1]?.event.step;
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
      {run?.running && !following && (
        <button className="button follow" onClick={onFollow}>
          Follow the run
        </button>
      )}
    </section>
  );
}

function stepless(run: Run | undefined, error: string): string {
  if (error) return error;
  if (!run) return "";
  if (!run.id) return "This test has not run yet.";
  if (run.running) return "Waiting for the first call to Tap.";
  return "No steps to show. The test made no call to Tap, or nobody told the server that the calls were this test's.";
}

/** The run as small pictures, one for each new screen. */
function Strip({ steps, at, onChoose }: { steps: Step[]; at: number; onChoose: (at: number) => void }) {
  const { picture } = useAccess();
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
          <img src={picture(frame.screen.evidenceId)} alt="" loading="lazy" style={{ aspectRatio: `${frame.screen.width} / ${frame.screen.height}` }} />
          <span>{frame.first + 1}</span>
        </button>
      ))}
    </div>
  );
}
