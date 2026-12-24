import { create } from "@bufbuild/protobuf";
import { expect, it } from "vitest";
import type { Action } from "./activity";
import { appsOf, failureReport, failureSpan, inSpan, problems, rowsIn } from "./failure";
import { LogEntrySchema, LogPriority } from "./gen/device_log_pb";
import { toRow } from "./log";

const S = 1_000_000_000n;

/** Only the fields the helpers read. */
function action(startS: bigint, endS: bigint, connectionId = "c1"): Action {
  return {
    connectionId,
    described: { verb: "Tap", target: 'res("pay")', input: "", outcome: "NOT_FOUND", detail: "No match in 5 s", why: ["No node matches"] },
    event: { clockId: "clock", startedMonotonicNs: startS * S, finishedMonotonicNs: endS * S, atEpochMs: 1_700_000_000_000n, durationMs: 5_000n },
  } as unknown as Action;
}

const row = (atS: number, priority: LogPriority, message: string, clockId = "clock", from: { pid?: number; tag?: string; packages?: string[] } = {}) =>
  toRow(BigInt(Math.round(atS * 10)), clockId, create(LogEntrySchema, { hostMonotonicNs: BigInt(Math.round(atS * 1e9)), hostTimeMs: 1_700_000_000_000n, kind: { case: "line", value: { priority, tag: "App", message, ...from } } }));

it("reads the log from the action before the failed one, at most 10 s before the call", () => {
  const tap = action(20n, 21n);
  const wait = action(22n, 27n);
  expect(failureSpan([tap, wait], wait)).toEqual({ clockId: "clock", from: 20n * S, to: 27n * S + 250_000_000n });
  const early = action(1n, 2n);
  expect(failureSpan([early, wait], wait)!.from).toBe(12n * S);
  // Another test's action, or none: only the call itself.
  expect(failureSpan([action(20n, 21n, "other"), wait], wait)!.from).toBe(22n * S);
  expect(failureSpan([wait], wait)!.from).toBe(22n * S);
});

it("keeps the rows inside, and of them what is worth reading first", () => {
  const span = { clockId: "clock", from: 20n * S, to: 27n * S };
  const rows = [row(19, LogPriority.ERROR, "before"), row(20, LogPriority.INFO, "fine"), row(21, LogPriority.WARN, "slow"), row(22, LogPriority.ERROR, "elsewhere", "other"), row(27, LogPriority.ERROR, "boom"), row(28, LogPriority.ERROR, "after")];
  const around = rowsIn(rows, span);
  expect(around.map((entry) => entry.text)).toEqual(["fine", "slow", "boom"]);
  expect(problems(around, new Set()).map((entry) => entry.text)).toEqual(["slow", "boom"]);
  expect(inSpan(rows[3], span)).toBe(false);
  expect(rowsIn(rows, undefined)).toEqual([]);
});

it("writes the failure out as text", () => {
  const report = failureReport(action(22n, 27n), { device: "Pixel 7 (emulator-5554), API 34", test: "CartTest.pays", log: problems([row(26, LogPriority.WARN, "low memory", "clock", { packages: ["android"] }), row(27, LogPriority.ERROR, "boom", "clock", { packages: ["shop"] })], new Set(["shop"])) });
  expect(report).toContain('CartTest.pays: Tap res("pay") failed\nNOT_FOUND: No match in 5 s\n  No node matches');
  expect(report).toContain("Device: Pixel 7 (emulator-5554), API 34");
  expect(report).toMatch(/Device log:\n[\d:.]+ E\/App: boom\n\nDevice log, other processes:\n[\d:.]+ W\/App: low memory$/);
});

it("joins the lines of one message, and tells the app's from the rest of the device", () => {
  const trace = { pid: 7, packages: ["com.shop"] };
  const system = { pid: 1, tag: "Wifi", packages: ["android"] };
  const rows = [
    row(22, LogPriority.ERROR, "IOException", "clock", trace),
    row(22.01, LogPriority.WARN, "no route", "clock", system),
    row(22.02, LogPriority.ERROR, "  at Pay.kt:4", "clock", trace),
    row(24, LogPriority.ERROR, "again", "clock", trace),
  ];
  const found = problems(rows, new Set(["com.shop"]));
  expect(found.map(({ text, rows, own }) => [text, rows, own])).toEqual([
    ["IOException\n  at Pay.kt:4", 2, true],
    ["no route", 1, false],
    ["again", 1, true],
  ]);
  expect(problems(rows, new Set()).every(({ own }) => own)).toBe(true);
});

it("takes the app from what the same test launched", () => {
  const launch = (packageName: string, connectionId: string) => ({ connectionId, event: { call: { case: "app", value: { packageName } } } }) as unknown as Action;
  const tap = { connectionId: "c1", event: { call: { case: "command", value: {} } } } as unknown as Action;
  expect([...appsOf([launch("com.shop", "c1"), launch("com.other", "c2"), tap], tap)]).toEqual(["com.shop"]);
});
