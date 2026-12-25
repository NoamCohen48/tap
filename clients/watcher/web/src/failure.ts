// Why an action failed, gathered from what the page already has: the error, the device log around
// it, and a report to paste into a bug. Pure, so it is unit-tested.

import type { Action } from "./activity";
import { clock, clockMs, duration } from "@parts/format";
import { LogPriority } from "./gen/device_log_pb";
import type { LogRow } from "./log";

/** How far before the failed call its log starts, when the action before it was longer ago. */
const LEAD_NS = 10_000_000_000n;
/** Lines the device wrote during the call can reach the daemon a little after it. */
const TRAIL_NS = 250_000_000n;

export type LogSpan = { clockId: string; from: bigint; to: bigint };

/** From the call until its reply, on the daemon's clock. */
export function callSpan(action: Action): LogSpan | undefined {
  const { clockId, startedMonotonicNs, finishedMonotonicNs, durationMs } = action.event;
  if (startedMonotonicNs === undefined) return undefined;
  return { clockId, from: startedMonotonicNs, to: finishedMonotonicNs ?? startedMonotonicNs + BigInt(durationMs) * 1_000_000n };
}

/**
 * The stretch of log that can explain [action]. It starts with the action before it, because what
 * a wait never sees was usually set off by the tap that came first; at most 10 s before the call.
 */
export function failureSpan(actions: Action[], action: Action): LogSpan | undefined {
  const call = callSpan(action);
  if (!call) return undefined;
  const before = actions[actions.indexOf(action) - 1];
  const previous = before && before.connectionId === action.connectionId ? callSpan(before) : undefined;
  const earliest = call.from - LEAD_NS;
  const from = previous && previous.clockId === call.clockId ? (previous.from > earliest ? previous.from : earliest) : call.from;
  return { clockId: call.clockId, from: from < call.from ? from : call.from, to: call.to + TRAIL_NS };
}

export const inSpan = (row: LogRow, span: LogSpan | undefined): boolean => span !== undefined && row.clockId === span.clockId && row.ns >= span.from && row.ns <= span.to;

/** Rows inside [span], oldest first. Rows arrive in time order, so this reads from the end. */
export function rowsIn(rows: LogRow[], span: LogSpan | undefined): LogRow[] {
  if (!span) return [];
  const found: LogRow[] = [];
  for (let index = rows.length - 1; index >= 0; index--) {
    const row = rows[index];
    if (row.clockId !== span.clockId) continue;
    if (row.ns < span.from) break;
    if (row.ns <= span.to) found.push(row);
  }
  return found.reverse();
}

/** Rows the same process logged under one tag this close together are one message: a stack trace. */
const SAME_NS = 100_000_000n;

export type Problem = {
  /** The first of its rows. */
  row: LogRow;
  text: string;
  /** How many rows it stands for. */
  rows: number;
  /** From the app under test, or the test itself; a device logs far more about the rest. */
  own: boolean;
};

/** The apps the test of [action] launched or managed, as far as its actions are still kept. */
export function appsOf(actions: Action[], action: Action): Set<string> {
  const apps = new Set<string>();
  for (const { connectionId, event } of actions) {
    if (connectionId === action.connectionId && event.call.case === "app" && event.call.value.packageName) apps.add(event.call.value.packageName);
  }
  return apps;
}

/**
 * What is worth reading first: warnings and errors, the test's own markers, and gaps. Lines of
 * one message are joined. While no app is known, every line counts as the app's.
 */
export function problems(rows: LogRow[], apps: ReadonlySet<string>): Problem[] {
  const found: Problem[] = [];
  const latest = new Map<string, { problem: Problem; ns: bigint }>();
  for (const row of rows) {
    const kind = row.entry.kind;
    if (kind.case !== "line") {
      if (row.kind === "marker" || row.kind === "gap") found.push({ row, text: row.text, rows: 1, own: true });
      continue;
    }
    if (row.priority < LogPriority.WARN) continue;
    const key = `${kind.value.pid} ${row.priority} ${row.tag}`;
    const last = latest.get(key);
    if (last && row.ns - last.ns <= SAME_NS) {
      last.problem.text += `\n${row.text}`;
      last.problem.rows++;
      last.ns = row.ns;
      continue;
    }
    const problem = { row, text: row.text, rows: 1, own: apps.size === 0 || kind.value.packages.some((name) => apps.has(name)) };
    found.push(problem);
    latest.set(key, { problem, ns: row.ns });
  }
  return found;
}

/** Problems of each kind in a report; the ones nearest the failure when there are more. */
const REPORTED = 40;

export type ReportContext = { device: string; test: string; log: Problem[] };

/** The failure as plain text, for a bug report or a chat. */
export function failureReport(action: Action, { device, test, log }: ReportContext): string {
  const { described, event } = action;
  const what = [described.verb, described.target, described.input && `← ${described.input}`].filter(Boolean).join(" ");
  const lines = [
    `${test}: ${what} failed`,
    `${described.outcome}${described.detail ? `: ${described.detail}` : ""}`,
    ...described.why.map((line) => `  ${line}`),
    "",
    `Device: ${device}`,
    `Time: ${new Date(Number(event.atEpochMs)).toLocaleDateString()} ${clock(event.atEpochMs)}, took ${duration(Number(event.durationMs) / 1000)}`,
  ];
  if (event.step) lines.push(`Step: ${event.step}`);
  const write = (title: string, from: Problem[]) => {
    if (from.length) lines.push("", title, ...from.slice(-REPORTED).map(({ row, text }) => `${clockMs(row.epochMs)} ${row.kind === "line" ? `${row.level}/${row.tag}: ` : ""}${text}`));
  };
  write("Device log:", log.filter((problem) => problem.own));
  write("Device log, other processes:", log.filter((problem) => !problem.own));
  return lines.join("\n");
}
