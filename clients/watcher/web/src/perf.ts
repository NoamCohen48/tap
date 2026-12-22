// The performance samples a test's own capture read, as the points of the scrubber's lanes: how
// long each frame took, memory and CPU. Built from the back end's records (live) or from a saved
// `performance.json` (Library).

import { fromJson, type JsonValue } from "@bufbuild/protobuf";
import type { FrameTiming, ProcessSample } from "./gen/performance_pb";
import { PerformanceRecordSchema, type PerformanceRecord, type WatchPerformanceResponse } from "./gen/watcher_pb";

/** Points kept per lane on the page: what the back end itself retains. */
const MAX_POINTS = 100_000;
const SLACK = 5_000;
/** A display's refresh period when neither the frame nor the capture names one: 60 Hz. */
const DEFAULT_PERIOD_NS = 16_666_667n;

export type Point = {
  /** When, on the daemon clock [clockId]. */
  clockId: string;
  ns: bigint;
  /** Milliseconds, megabytes or percent of one core. */
  value: number;
  /** A frame that missed its deadline. */
  late?: boolean;
  /** A saved sample: its place in the recording, in seconds. */
  offset?: number;
};

export type LaneKind = "frames" | "memory" | "cpu";
export type Lane = { kind: LaneKind; label: string; unit: string; points: Point[] };

/** From the intended vsync until the frame was completed: Android's own frame duration. */
export function frameMs(frame: FrameTiming): number {
  return Number(frame.frameCompletedNs - frame.intendedVsyncNs) / 1e6;
}

/**
 * Whether a frame came too late for its vsync: past the deadline Android printed (12+), else
 * longer than one refresh period. A frame Android leaves out of its statistics (nonzero flags:
 * the first of a window, a resize) is never late.
 */
export function isLate(frame: FrameTiming, displayPeriodNs = DEFAULT_PERIOD_NS): boolean {
  if (frame.flags !== 0n) return false;
  // Android prints a huge deadline when it has none.
  const deadline = frame.frameDeadlineNs;
  if (deadline !== undefined && deadline > frame.intendedVsyncNs && deadline < frame.intendedVsyncNs + 1_000_000_000n) return frame.frameCompletedNs > deadline;
  return frame.frameCompletedNs - frame.intendedVsyncNs > displayPeriodNs;
}

/** One device's points, each lane in time order. Mutable with a version, like the log store. */
export class PerfStore {
  frames: Point[] = [];
  memory: Point[] = [];
  cpu: Point[] = [];
  /** Resident memory from `/proc`, shown when the capture takes no `meminfo` samples. */
  private rss: Point[] = [];
  /** The app the newest capture samples. */
  packageName = "";
  version = 0;
  lastSeq = 0n;
  private periodNs = DEFAULT_PERIOD_NS;
  private previous?: { clockId: string; sample: ProcessSample };

  receive(response: WatchPerformanceResponse): boolean {
    let added = false;
    for (const record of response.records) {
      if (record.seq <= this.lastSeq) continue;
      this.lastSeq = record.seq;
      this.add(record);
      added = true;
    }
    if (added) this.version++;
    return added;
  }

  add(record: PerformanceRecord, offset?: number): void {
    const { clockId, sample } = record;
    if (sample.case === undefined) return;
    if (record.packageName) this.packageName = record.packageName;
    const point = (value: number, late?: boolean): Point => ({ clockId, ns: sample.value.hostMonotonicNs ?? 0n, value, late, offset });
    switch (sample.case) {
      case "displayRefresh":
        if (sample.value.refreshPeriodNs > 0n) this.periodNs = sample.value.refreshPeriodNs;
        break;
      case "frame":
        this.frames = insert(this.frames, point(frameMs(sample.value), isLate(sample.value, this.periodNs)));
        break;
      case "memory":
        if (sample.value.totalPssKb !== undefined) this.memory = insert(this.memory, point(Number(sample.value.totalPssKb) / 1024));
        break;
      case "process": {
        const now = sample.value;
        const last = this.previous;
        this.previous = { clockId, sample: now };
        this.rss = insert(this.rss, point(Number(now.rssKb) / 1024));
        const elapsed = last ? Number(now.hostMonotonicNs - last.sample.hostMonotonicNs) : 0;
        // CPU time is counted per process: a new pid starts a new count.
        if (!last || last.clockId !== clockId || last.sample.pid !== now.pid || elapsed <= 0 || now.ticksPerSecond <= 0) break;
        const ticks = Number(now.userTicks + now.systemTicks - last.sample.userTicks - last.sample.systemTicks);
        this.cpu = insert(this.cpu, point((100 * ticks * 1e9) / now.ticksPerSecond / elapsed));
        break;
      }
      case "event":
        break;
    }
  }

  /** The lanes that have points. */
  lanes(): Lane[] {
    const lanes: Lane[] = [
      { kind: "frames", label: "Frame time", unit: "ms", points: this.frames },
      this.memory.length ? { kind: "memory", label: "Memory (PSS)", unit: "MB", points: this.memory } : { kind: "memory", label: "Memory (RSS)", unit: "MB", points: this.rss },
      { kind: "cpu", label: "CPU", unit: "% of a core", points: this.cpu },
    ];
    return lanes.filter((lane) => lane.points.length > 0);
  }
}

/** [points] with [point] in time order (the windows of one read come one after the other). */
function insert(points: Point[], point: Point): Point[] {
  let at = points.length;
  while (at > 0 && points[at - 1].clockId === point.clockId && points[at - 1].ns > point.ns) at--;
  if (at === points.length) points.push(point);
  else points.splice(at, 0, point);
  return points.length > MAX_POINTS + SLACK ? points.slice(points.length - MAX_POINTS) : points;
}

type SavedPerformance = { samples?: { offsetUs: string; record: JsonValue }[] };

/** The points of a saved `performance.json`. */
export function savedPerformance(json: SavedPerformance): PerfStore {
  const store = new PerfStore();
  for (const saved of json.samples ?? []) {
    store.add(fromJson(PerformanceRecordSchema, saved.record, { ignoreUnknownFields: true }), Number(saved.offsetUs) / 1e6);
  }
  store.version = 1;
  return store;
}

/** One column of a lane: its highest point, how many fell in it, and whether a late frame did. */
export type Column = { at: number; point: Point; count: number; late: boolean };

/** The highest point per [slots]-th of the visible track. */
export function columns(points: Point[], fraction: (point: Point) => number, slots = 400): Column[] {
  const bySlot = new Map<number, Column>();
  for (const point of points) {
    const at = fraction(point);
    if (!(at >= 0 && at <= 1)) continue;
    const slot = Math.min(slots - 1, Math.floor(at * slots));
    const column = bySlot.get(slot);
    if (!column) bySlot.set(slot, { at: (slot + 0.5) / slots, point, count: 1, late: point.late === true });
    else {
      column.count++;
      if (point.value > column.point.value) column.point = point;
      if (point.late) column.late = true;
    }
  }
  return [...bySlot.values()].sort((a, b) => a.at - b.at);
}

/** The column at or nearest to [at], within [reach] of the track. */
export function nearest(found: Column[], at: number, reach = 0.02): Column | undefined {
  let best: Column | undefined;
  for (const column of found) if (!best || Math.abs(column.at - at) < Math.abs(best.at - at)) best = column;
  return best && Math.abs(best.at - at) <= reach ? best : undefined;
}

export function amount(lane: Pick<Lane, "kind">, value: number): string {
  if (lane.kind === "frames") return `${value < 10 ? value.toFixed(1) : Math.round(value)} ms`;
  if (lane.kind === "memory") return `${Math.round(value)} MB`;
  return `${Math.round(value)}%`;
}

/** What happened between two moments on one clock: the numbers beside a selected action. */
export function during(store: PerfStore, clockId: string, fromNs: bigint, toNs: bigint): string {
  const within = (points: Point[]) => points.filter((p) => p.clockId === clockId && p.ns >= fromNs && p.ns <= toNs);
  const parts: string[] = [];
  const frames = within(store.frames);
  if (frames.length) {
    const late = frames.filter((p) => p.late).length;
    parts.push(`${frames.length} ${frames.length === 1 ? "frame" : "frames"}, ${late} late, slowest ${amount({ kind: "frames" }, Math.max(...frames.map((p) => p.value)))}`);
  }
  for (const lane of store.lanes()) {
    if (lane.kind === "frames") continue;
    const points = within(lane.points);
    if (points.length) parts.push(`${lane.kind === "cpu" ? "CPU" : "memory"} up to ${amount(lane, Math.max(...points.map((p) => p.value)))}`);
  }
  return parts.join(" · ");
}
