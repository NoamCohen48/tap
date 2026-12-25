import { create, type MessageInitShape } from "@bufbuild/protobuf";
import { describe, expect, it } from "vitest";
import { AppDeath_Kind, CommandEvidenceSchema } from "@gen/command_pb";
import { LogPriority } from "@gen/device_log_pb";
import { LoggedEventSchema } from "@gen/event_log_pb";
import { EvidenceMissingReason, EvidenceMoment, EvidenceStatus, ScreenEvidenceSchema } from "@gen/evidence_pb";
import { HistoryEntrySchema } from "@gen/history_pb";
import { latestOf, logRow, stepsOf, type Kept } from "./run";

const { BEFORE_INPUT, AFTER_WAIT, CLOSING } = EvidenceMoment;

const kept = (evidenceId: string, at: number, parts: Omit<MessageInitShape<typeof ScreenEvidenceSchema>, "$typeName"> = {}, gone = ""): Kept => ({
  info: create(ScreenEvidenceSchema, {
    evidenceId,
    serial: "a",
    image: { status: EvidenceStatus.CAPTURED, capturedMonotonicNs: BigInt(at) },
    imageWidth: 10,
    imageHeight: 20,
    ...parts,
  }),
  displayWidth: 100,
  displayHeight: 200,
  gone,
});

const call = (seq: number, from: number, until: number, serial = "a") =>
  create(LoggedEventSchema, { seq: BigInt(seq), serial, startedMonotonicNs: BigInt(from), finishedMonotonicNs: BigInt(until) });

describe("the screens around a call", () => {
  it("are the ones read for it", () => {
    const [step] = stepsOf([call(1, 10, 20)], [], [kept("wait", 19, { callSeq: 1n, moment: AFTER_WAIT }), kept("input", 9, { callSeq: 1n, moment: BEFORE_INPUT })]);
    expect(step.before).toMatchObject({ evidenceId: "input", borrowed: false, width: 10, displayWidth: 100, missing: "" });
    expect(step.after).toMatchObject({ evidenceId: "wait", borrowed: false });
  });

  it("are the ones the call names, whichever call they were read for", () => {
    const event = call(2, 30, 40);
    event.evidence = create(CommandEvidenceSchema, { beforeEvidenceId: "one", afterEvidenceId: "two" });
    const [step] = stepsOf([event], [], [kept("one", 1, { callSeq: 1n }), kept("two", 99, { callSeq: 3n })]);
    expect([step.before?.evidenceId, step.after?.evidenceId, step.after?.borrowed]).toEqual(["one", "two", false]);
  });

  it("are the nearest ones of the same device when none was read for it", () => {
    const screens = [kept("late", 90), kept("near", 25, { moment: CLOSING }), kept("early", 1), kept("just", 8), kept("other", 9, { serial: "b" })];
    const [step, other] = stepsOf([call(1, 10, 20), call(2, 10, 20, "c")], [], screens);
    expect(step.before).toMatchObject({ evidenceId: "just", borrowed: true });
    expect(step.after).toMatchObject({ evidenceId: "near", borrowed: true });
    expect([other.before, other.after]).toEqual([undefined, undefined]);
  });

  it("end before a call that still runs", () => {
    const [step] = stepsOf([call(1, 10, 0)], [0], [kept("just", 8), kept("later", 12)]);
    expect(step).toMatchObject({ running: true, before: { evidenceId: "just" } });
    expect(step.after).toBeUndefined();
  });

  it("say why there is no picture", () => {
    const secure = kept("secure", 1, { image: { status: EvidenceStatus.MISSING, reason: EvidenceMissingReason.SECURE_WINDOW, capturedMonotonicNs: 1n } });
    expect(latestOf([secure])[0]).toMatchObject({ width: 0, missing: "The app forbids pictures of this screen" });
    expect(latestOf([kept("gone", 1, {}, "It is not in this file")])[0]).toMatchObject({ width: 0, missing: "It is not in this file" });
  });
});

it("takes the newest screen of each device", () => {
  expect(latestOf([kept("b1", 3, { serial: "b" }), kept("a2", 2), kept("a1", 1)]).map((screen) => screen.evidenceId)).toEqual(["a2", "b1"]);
});

describe("a row of the log", () => {
  const row = (kind: MessageInitShape<typeof HistoryEntrySchema>["kind"]) => logRow(create(HistoryEntrySchema, { receivedAtMs: 5n, kind }), "a");

  it("is a line, a marker, a gap or a death", () => {
    expect(row({ case: "line", value: { priority: LogPriority.WARN, tag: "Pay", message: "slow", packages: ["com.shop"] } })).toEqual({ atEpochMs: 5n, serial: "a", priority: "W", tag: "Pay", message: "slow", packages: ["com.shop"] });
    expect(row({ case: "marker", value: "test a" })?.message).toBe("— test a —");
    expect(row({ case: "gap", value: "buffer full" })?.message).toBe("Lines may be missing here: buffer full");
    const death = { kind: AppDeath_Kind.CRASH, packageName: "com.shop", processName: "com.shop", exceptionClass: "E", message: "boom" };
    expect(row({ case: "death", value: { serial: "b", death } })).toMatchObject({ serial: "b", priority: "F", message: "com.shop crashed: E boom" });
  });

  it("is nothing for a call", () => {
    expect(row({ case: "call", value: {} })).toBeUndefined();
  });
});
