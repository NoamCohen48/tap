// What the view works out about one run, without React.

import { describe, failed as callFailed } from "@parts/describe";
import type { LoggedEvent, SourceLocation } from "@gen/event_log_pb";
import type { ScreenNode } from "@gen/device_pb";
import { TextProperty, MatchMode, type Node, type Selector } from "@gen/selector_pb";
import { TestOutcome } from "@gen/test_pb";
import type { Span } from "./access";
import type { Run, Step } from "./run";

export type Mark = "none" | "queued" | "running" | "passed" | "failed" | "skipped" | "incomplete";

const MARKS: Record<number, Mark> = {
  [TestOutcome.PASSED]: "passed",
  [TestOutcome.FAILED]: "failed",
  [TestOutcome.SKIPPED]: "skipped",
  [TestOutcome.INCOMPLETE]: "incomplete",
};

export const WORDS: Record<Mark, string> = {
  none: "Not run",
  queued: "Waiting",
  running: "Running",
  passed: "Passed",
  failed: "Failed",
  skipped: "Skipped",
  incomplete: "Did not finish",
};

export const outcomeMark = (outcome: TestOutcome): Mark => MARKS[outcome] ?? "none";

/** The step to open first: the newest while the test runs, else the last one that failed, else the last. */
export function openingStep(run: Run): number {
  const last = run.steps.length - 1;
  if (run.running) return last;
  // A step a test expects to fail is not why a passing one is looked at.
  if (run.outcome !== TestOutcome.PASSED) {
    for (let at = last; at >= 0; at--) if (callFailed(run.steps[at].event)) return at;
  }
  return last;
}

/** The call to Tap that failed the test; undefined when something else did, such as an assertion. */
export function failedCall(run: Run): LoggedEvent | undefined {
  const at = run.failure?.source[0];
  const event = run.steps.findLast((step) => callFailed(step.event))?.event;
  return at && event?.source.some((line) => line.file === at.file && line.line === at.line) ? event : undefined;
}

/**
 * What a failure says in one line. An SDK's error names an element as the device sees it, so when a
 * call to Tap is what failed the test, that call's own words are shown instead.
 */
export function failureLine(run: Run): string {
  const event = failedCall(run);
  if (!event) return run.failure!.message.split("\n", 1)[0];
  const said = describe(event);
  const why = said.why.join("; ") || said.detail || said.outcome.replaceAll("_", " ").toLowerCase();
  return `${[said.verb, withoutPackage(said.target), said.input].filter(Boolean).join(" ")} – ${why}`;
}

/** The line to show for a step: the test's own, or the helper's that made the call. */
export function sourceOf(step: Step | undefined, frame: number): SourceLocation | undefined {
  const source = step?.event.source ?? [];
  return source[Math.min(frame, source.length - 1)];
}

/** Until when the log belongs to a step: the start of the next one on its device. */
export function stepWindow(run: Run, at: number): Span {
  const event = run.steps[at]?.event;
  if (!event) return { from: 0n, until: 0n };
  const next = run.steps.slice(at + 1).find((step) => step.event.serial === event.serial)?.event;
  return { from: event.atEpochMs, until: next ? next.atEpochMs : 0n };
}

/** The element a person means by a point: the smallest one there, one that takes input before one that does not. */
export function elementAt(nodes: ScreenNode[], x: number, y: number): number {
  let best = -1;
  let bestArea = Infinity;
  nodes.forEach((node, at) => {
    const b = node.bounds;
    if (!b || x < b.left || x >= b.right || y < b.top || y >= b.bottom) return;
    const area = (b.right - b.left) * (b.bottom - b.top);
    if (area < bestArea || (area === bestArea && node.interactive)) {
      best = at;
      bestArea = area;
    }
  });
  return best;
}

const FUNCTIONS: Record<number, string> = {
  [TextProperty.PROPERTY_TEXT]: "text",
  [TextProperty.PROPERTY_CONTENT_DESCRIPTION]: "desc",
};

function part(node: Node): string | undefined {
  const kind = node.kind;
  if (kind.case === "resource") return kind.value.packageName ? `res_id(${JSON.stringify(kind.value.packageName)}, ${JSON.stringify(kind.value.name)})` : `res(${JSON.stringify(kind.value.name)})`;
  if (kind.case === "match" && kind.value.mode === MatchMode.MATCH_EXACT && !kind.value.ignoreCase && FUNCTIONS[kind.value.property]) return `${FUNCTIONS[kind.value.property]}(${JSON.stringify(kind.value.value)})`;
  return undefined;
}

/** A simple selector as Python code for `app.element(…)`, which adds the app's package itself; undefined for any other. */
export function pythonSelector(selector: Selector | undefined): string | undefined {
  if (!selector?.node) return undefined;
  const nodes = selector.node.kind.case === "allOf" ? selector.node.kind.value.nodes : [selector.node];
  const parts = nodes
    .filter((node) => !(node.kind.case === "match" && node.kind.value.property === TextProperty.PROPERTY_PACKAGE_NAME))
    .map(part);
  if (!parts.length || parts.includes(undefined)) return undefined;
  const joined = parts.join(" & ");
  const pick = selector.pick.case === "first" ? ".first()" : selector.pick.case === "at" ? `.at(${selector.pick.value.index})` : "";
  return pick && parts.length > 1 ? `(${joined})${pick}` : joined + pick;
}

/** A selector's text for a row, without the app's own package, which every element of an app carries. The call's details keep it. */
export const withoutPackage = (target: string): string => target.replace(/(?<=.) & pkg\("[^"]*"\)/g, "");
