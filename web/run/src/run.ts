// One run of one test as the view shows it: its calls, and which kept screen belongs before and
// after each. The page of `tap-test ui` and the saved file both make it here from the daemon's messages.

import type { LoggedEvent } from "@gen/event_log_pb";
import { EvidenceMissingReason, EvidenceMoment, EvidenceStatus, type ScreenEvidence } from "@gen/evidence_pb";
import type { HistoryEntry } from "@gen/history_pb";
import { AppDeath_Kind } from "@gen/command_pb";
import { LogPriority } from "@gen/device_log_pb";
import type { TestFailure, TestOutcome } from "@gen/test_pb";

/** A kept screen. */
export type Screen = {
  /** Names it in `Access`. */
  evidenceId: string;
  serial: string;
  /** Pixels of the picture; 0 when there is none, and `missing` says why. */
  width: number;
  height: number;
  displayWidth: number;
  displayHeight: number;
  missing: string;
  /** It was not read for this call but for the one before or after it, or at the end of the test. */
  borrowed: boolean;
};

/** One call to Tap. While it runs only its start is known. */
export type Step = { event: LoggedEvent; running: boolean; before?: Screen; after?: Screen };

export type Run = {
  id: string;
  testId: string;
  running: boolean;
  outcome: TestOutcome;
  startedAtEpochMs: bigint;
  serials: string[];
  steps: Step[];
  /** The newest screen of each device. */
  latest: Screen[];
  failure?: TestFailure;
  /** The runner's own text of the failure. */
  failureText: string;
};

/** A screen as it was kept: what is known of it, and why its picture cannot be shown although it was taken. */
export type Kept = { info: ScreenEvidence; displayWidth: number; displayHeight: number; gone: string };

const MISSING: Partial<Record<EvidenceMissingReason, string>> = {
  [EvidenceMissingReason.SECURE_WINDOW]: "The app forbids pictures of this screen",
  [EvidenceMissingReason.TIMED_OUT]: "The app did not answer in time",
  [EvidenceMissingReason.DRIVER_BUSY]: "The driver was busy",
  [EvidenceMissingReason.DRIVER_LOST]: "The connection to the device was lost",
  [EvidenceMissingReason.DETACHED]: "The device was given back first",
  [EvidenceMissingReason.CAPTURE_FAILED]: "Android refused the picture",
  [EvidenceMissingReason.TOO_LARGE]: "The picture was too large",
  [EvidenceMissingReason.UNSUPPORTED]: "The driver cannot take pictures",
  [EvidenceMissingReason.OTHER_APP]: "Another app was on the screen",
  [EvidenceMissingReason.STORAGE_LIMIT]: "The daemon's storage was full",
  [EvidenceMissingReason.EXPIRED]: "No longer kept",
};

const takenAt = ({ info }: Kept): bigint => info.image?.capturedMonotonicNs || info.screen?.capturedMonotonicNs || 0n;

function screenOf({ info, displayWidth, displayHeight, gone }: Kept, borrowed: boolean): Screen {
  const pictured = info.image?.status === EvidenceStatus.CAPTURED && !gone;
  return {
    evidenceId: info.evidenceId,
    serial: info.serial,
    width: pictured ? info.imageWidth : 0,
    height: pictured ? info.imageHeight : 0,
    displayWidth,
    displayHeight,
    missing: pictured ? "" : gone || MISSING[info.image?.reason ?? 0] || info.image?.detail || "No picture was taken",
    borrowed,
  };
}

/**
 * The calls in order, each with the screen around it: the one read for it, else the nearest one read on
 * that device before it began or after it ended. `running` holds the places of calls that have not ended.
 */
export function stepsOf(calls: LoggedEvent[], running: number[], kept: Kept[]): Step[] {
  const byId = new Map<string, Kept>();
  const own = new Map<string, Kept>();
  const byDevice = new Map<string, Kept[]>();
  for (const each of [...kept].sort((a, b) => Number(takenAt(a) - takenAt(b)))) {
    const { info } = each;
    byId.set(info.evidenceId, each);
    if (info.callSeq !== undefined) own.set(`${info.callSeq}/${info.moment === EvidenceMoment.BEFORE_INPUT}`, each);
    if (!takenAt(each)) continue;
    const same = byDevice.get(info.serial);
    if (same) same.push(each);
    else byDevice.set(info.serial, [each]);
  }
  const open = new Set(running);
  return calls.map((event, index) => {
    const step: Step = { event, running: open.has(index) };
    const near = byDevice.get(event.serial) ?? [];
    const before = byId.get(event.evidence?.beforeEvidenceId ?? "") ?? own.get(`${event.seq}/true`);
    const from = event.startedMonotonicNs;
    const earlier = before ?? (from ? near.findLast((each) => takenAt(each) <= from) : undefined);
    if (earlier) step.before = screenOf(earlier, !before);
    if (step.running) return step;
    const after = byId.get(event.evidence?.afterEvidenceId ?? "") ?? own.get(`${event.seq}/false`);
    const until = event.finishedMonotonicNs;
    const later = after ?? (until ? near.find((each) => takenAt(each) >= until) : undefined);
    if (later) step.after = screenOf(later, !after);
    return step;
  });
}

/** The newest screen of each device. */
export function latestOf(kept: Kept[]): Screen[] {
  const newest = new Map<string, Kept>();
  for (const each of kept) {
    const held = newest.get(each.info.serial);
    if (!held || takenAt(each) > takenAt(held)) newest.set(each.info.serial, each);
  }
  return [...newest].sort(([a], [b]) => (a < b ? -1 : 1)).map(([, each]) => screenOf(each, false));
}

/** A line of the device log, or what else is said between them. */
export type LogRow = {
  atEpochMs: bigint;
  serial: string;
  /** V, D, I, W, E or F; empty for what is not a line of the app or the system. */
  priority: string;
  tag: string;
  message: string;
  packages: string[];
};

/** `serial` is that of the entry's source. Undefined for an entry that is no part of a log. */
export function logRow({ kind, receivedAtMs }: HistoryEntry, serial: string): LogRow | undefined {
  const row = { atEpochMs: receivedAtMs, serial, priority: "", tag: "", packages: [] as string[] };
  switch (kind.case) {
    case "line": {
      const { priority, tag, message, packages } = kind.value;
      return { ...row, priority: priority ? LogPriority[priority][0] : "", tag, message, packages };
    }
    case "marker":
      return { ...row, message: `— ${kind.value} —` };
    case "gap":
      return { ...row, message: `Lines may be missing here: ${kind.value}` };
    case "death": {
      const { death } = kind.value;
      if (!death) return undefined;
      const what = death.kind === AppDeath_Kind.ANR ? "stopped answering" : "crashed";
      const why = death.stackTrace || `${death.exceptionClass} ${death.message}`.trim();
      return { ...row, serial: kind.value.serial, priority: "F", tag: death.processName, message: `${death.packageName} ${what}: ${why}`, packages: [death.packageName] };
    }
    default:
      return undefined;
  }
}
