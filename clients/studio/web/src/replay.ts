// Replaying recorded steps from the page: one Replay stream at a time, each step's state as it
// runs, and a summary when it ends. Stopping cancels the stream; the studio finishes the step
// that is running (a sent command is never interrupted).

import { Code, ConnectError } from "@connectrpc/connect";
import { useCallback, useRef, useState } from "react";
import type { StudioClient } from "./api";
import { errorMessage } from "./frames";
import { RunStatus, type Outcome, type PerformanceNumbers, type RunResult } from "./gen/studio_pb";

export type StepState = "run" | "ok" | "fail";

export type ReplayRequest = { fromStepId?: string; only?: boolean; secretValues?: Record<string, string>; measurePackage?: string };

/** How a replay ended. A failed step is named by id: the page numbers it when it shows it, since
 *  steps can be inserted while the replay runs (a prepended cold launch). */
export type ReplaySummary = {
  tone: "ok" | "fail" | "info";
  text: string;
  failedStepId?: string;
  /** Stopped from the page: when the step it had sent finishes, the server knows how this ended. */
  stoppedAfter?: number;
};

/** What a measured replay's capture says of the app, in all and per step id. */
export type Measured = { packageName: string; total?: PerformanceNumbers; problem: string; steps: Record<string, PerformanceNumbers> };

function measuredIn(run: RunResult): Measured | null {
  if (!run.performance) return null;
  const { packageName, total, problem } = run.performance;
  const steps: Measured["steps"] = {};
  for (const step of run.steps) if (step.performance) steps[step.stepId] = step.performance;
  return { packageName, total, problem, steps };
}

export function describeNumbers(numbers: PerformanceNumbers): string {
  const parts = [`${numbers.frames} frame${numbers.frames === 1 ? "" : "s"}`];
  if (numbers.frames > 0) parts.push(`${numbers.lateFrames} late`);
  if (numbers.slowestFrameMs !== undefined) parts.push(`slowest ${Math.round(numbers.slowestFrameMs)} ms`);
  if (numbers.maxCpuPercent !== undefined) parts.push(`CPU up to ${Math.round(numbers.maxCpuPercent)}%`);
  if (numbers.maxRssKb !== undefined) parts.push(`memory up to ${Math.round(Number(numbers.maxRssKb) / 1024)} MB`);
  return parts.join(" · ");
}

export const passed = (outcome: Outcome | undefined) => !!outcome && !outcome.error && !outcome.failure && !outcome.mismatch;

export function useReplay(client: StudioClient, onOutcome: (stepId: string, outcome: Outcome) => void) {
  const [running, setRunning] = useState(false);
  const [stopping, setStopping] = useState(false);
  const [states, setStates] = useState<Record<string, StepState>>({});
  const [summary, setSummary] = useState<ReplaySummary | null>(null);
  const [measured, setMeasured] = useState<Measured | null>(null);
  const abort = useRef<AbortController | null>(null);

  const start = useCallback(
    async (request: ReplayRequest, alreadyRan = 0) => {
      if (abort.current) return;
      const controller = new AbortController();
      abort.current = controller;
      setRunning(true);
      setStopping(false);
      setStates({});
      setSummary(null);
      setMeasured(null);
      const startedAt = Date.now();
      // Steps run just before the stream (a prepended cold launch) count in the summary.
      let ran = alreadyRan;
      let last: string | null = null;
      let runId = "";
      let failure: { stepId: string; message: string } | null = null;
      try {
        const stream = client.replay(
          { fromStepId: request.fromStepId ?? "", only: request.only ?? false, secretValues: request.secretValues ?? {}, measurePackage: request.measurePackage ?? "" },
          { signal: controller.signal },
        );
        for await (const event of stream) {
          runId = event.runId;
          if (!event.outcome) {
            last = event.stepId;
            setStates((s) => ({ ...s, [event.stepId]: "run" }));
            continue;
          }
          ran++;
          const ok = passed(event.outcome);
          setStates((s) => ({ ...s, [event.stepId]: ok ? "ok" : "fail" }));
          onOutcome(event.stepId, event.outcome);
          if (!ok) failure = { stepId: event.stepId, message: event.message };
        }
        if (failure) {
          setSummary({ tone: "fail", text: failure.message, failedStepId: failure.stepId });
        } else {
          setSummary({ tone: "ok", text: ran === 1 ? "The step passed." : `All ${ran} steps passed.` });
        }
        const packageName = request.measurePackage;
        if (packageName && runId) {
          await client.getRun({ id: runId }).then(
            ({ run }) => run && setMeasured(measuredIn(run)),
            (e: unknown) => setMeasured({ packageName, problem: `the numbers could not be read: ${errorMessage(e)}`, steps: {} }),
          );
        }
      } catch (e) {
        if (e instanceof ConnectError && e.code === Code.Canceled) {
          const stopped = last;
          setStates((s) => {
            if (!stopped || s[stopped] !== "run") return s;
            const { [stopped]: _running, ...rest } = s;
            return rest;
          });
          setSummary({ tone: "info", text: `Stopped after ${ran} step${ran === 1 ? "" : "s"}.`, stoppedAfter: startedAt });
        } else {
          setSummary({ tone: "fail", text: errorMessage(e) });
        }
      } finally {
        abort.current = null;
        setRunning(false);
        setStopping(false);
      }
    },
    [client, onOutcome],
  );

  const stop = useCallback(() => {
    setStopping(true);
    abort.current?.abort();
  }, []);

  /** The summary of a stopped replay, from the run the server kept for it. */
  const settle = useCallback((run: RunResult, why: string) => {
    setMeasured(measuredIn(run));
    const plural = run.ran === 1 ? "step" : "steps";
    if (run.status === RunStatus.FAILED) {
      setSummary({ tone: "fail", text: why, failedStepId: run.failedStepId });
    } else if (run.status === RunStatus.PASSED) {
      setSummary({ tone: "ok", text: run.ran === 1 ? "The step passed." : `All ${run.ran} steps passed.` });
    } else {
      setSummary({ tone: "info", text: `Stopped after ${run.ran} ${plural}.` });
    }
  }, []);

  const clearSummary = () => {
    setSummary(null);
    setMeasured(null);
  };
  return { running, stopping, states, summary, measured, start, stop, settle, clearSummary };
}
