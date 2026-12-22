import { create, toJson, type MessageInitShape } from "@bufbuild/protobuf";
import { describe, expect, it } from "vitest";
import { FrameTimingSchema } from "./gen/performance_pb";
import { PerformanceRecordSchema, WatchPerformanceResponseSchema, type PerformanceRecord } from "./gen/watcher_pb";
import { amount, columns, during, isLate, nearest, PerfStore, savedPerformance, type Point } from "./perf";

const MS = 1_000_000n;
type Sample = NonNullable<MessageInitShape<typeof PerformanceRecordSchema>["sample"]>;
let seq = 0n;
const record = (sample: Sample): PerformanceRecord => create(PerformanceRecordSchema, { seq: ++seq, clockId: "clock", packageName: "com.example", sample });
const frame = (atMs: bigint, ms: bigint, extra: { flags?: bigint; frameDeadlineNs?: bigint } = {}) =>
  record({ case: "frame", value: { intendedVsyncNs: 5_000n * MS, frameCompletedNs: (5_000n + ms) * MS, hostMonotonicNs: atMs * MS, ...extra } });
const process = (atMs: bigint, ticks: bigint, pid = 7, rssKb = 2048n) =>
  record({ case: "process", value: { hostMonotonicNs: atMs * MS, pid, userTicks: ticks, ticksPerSecond: 100, rssKb } });
const store = (records: PerformanceRecord[]) => {
  const result = new PerfStore();
  result.receive(create(WatchPerformanceResponseSchema, { records }));
  return result;
};
const values = (points: Point[]) => points.map((point) => [Number(point.ns / MS), point.value]);

describe("PerfStore", () => {
  it("turns samples into lanes in time order, once each", () => {
    const records = [frame(30n, 8n), frame(10n, 40n), process(100n, 10n), process(200n, 15n), process(300n, 0n, 8), record({ case: "memory", value: { hostMonotonicNs: 50n * MS, totalPssKb: 10240n } })];
    const perf = store(records);
    expect(values(perf.frames)).toEqual([[10, 40], [30, 8]]);
    expect(perf.frames.map((point) => point.late)).toEqual([true, false]);
    // 5 ticks of 10 ms in 100 ms; the new pid starts over.
    expect(values(perf.cpu)).toEqual([[200, 50]]);
    expect(perf.lanes().map((lane) => lane.label)).toEqual(["Frame time", "Memory (PSS)", "CPU"]);
    expect(perf.packageName).toBe("com.example");
    expect(perf.receive(create(WatchPerformanceResponseSchema, { records }))).toBe(false);
    expect(perf.frames).toHaveLength(2);
  });

  it("shows resident memory when the capture dumps no meminfo, and no empty lanes", () => {
    const perf = store([process(100n, 10n)]);
    expect(perf.lanes().map((lane) => [lane.label, lane.points.length])).toEqual([["Memory (RSS)", 1]]);
    expect(store([]).lanes()).toEqual([]);
  });

  it("reads a saved file onto the recording's timeline", () => {
    const samples = [frame(10n, 40n), frame(30n, 8n)].map((entry, index) => ({ offsetUs: String(index * 500_000), record: toJson(PerformanceRecordSchema, entry) }));
    expect(savedPerformance({ samples }).frames.map((point) => [point.offset, point.value])).toEqual([[0, 40], [0.5, 8]]);
  });
});

describe("isLate", () => {
  const timing = (ms: bigint, extra = {}) => create(FrameTimingSchema, { intendedVsyncNs: 100n * MS, frameCompletedNs: (100n + ms) * MS, ...extra });
  it("prefers Android's deadline, then the refresh period", () => {
    expect(isLate(timing(20n, { frameDeadlineNs: 125n * MS }))).toBe(false);
    expect(isLate(timing(30n, { frameDeadlineNs: 125n * MS }))).toBe(true);
    expect(isLate(timing(12n))).toBe(false);
    expect(isLate(timing(12n), 8n * MS)).toBe(true);
    // No deadline is a huge number; a flagged frame is not counted by Android.
    expect(isLate(timing(20n, { frameDeadlineNs: 9223372036854775807n }))).toBe(true);
    expect(isLate(timing(400n, { flags: 1n }))).toBe(false);
  });
});

describe("drawing", () => {
  const point = (at: number, value: number, late = false): Point => ({ clockId: "clock", ns: 0n, value, late, offset: at });
  it("keeps the highest point of a column and whether a late frame fell in it", () => {
    const found = columns([point(0.1, 5), point(0.11, 9), point(0.12, 7, true), point(0.9, 1), point(1.2, 99)], (p) => p.offset!, 10);
    expect(found.map((column) => [column.point.value, column.count, column.late])).toEqual([[9, 3, true], [1, 1, false]]);
    expect(nearest(found, 0.16)?.point.value).toBe(9);
    expect(nearest(found, 0.5)).toBeUndefined();
  });
  it("says what happened during an action", () => {
    const perf = store([frame(10n, 40n), frame(30n, 8n), frame(90n, 100n), process(10n, 0n), process(60n, 1n)]);
    expect(during(perf, "clock", 0n, 60n * MS)).toBe("2 frames, 1 late, slowest 40 ms · memory up to 2 MB · CPU up to 20%");
    expect(during(perf, "other", 0n, 60n * MS)).toBe("");
    expect(amount({ kind: "frames" }, 4.25)).toBe("4.3 ms");
  });
});
