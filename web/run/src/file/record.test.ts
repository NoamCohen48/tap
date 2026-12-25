import { gzipSync } from "node:zlib";
import { create, toBinary } from "@bufbuild/protobuf";
import { expect, it } from "vitest";
import { EvidenceStatus } from "@gen/evidence_pb";
import { TestOutcome, TestRecordSchema } from "@gen/test_pb";
import { accessTo, runOf, unpack } from "./record";

const image = { status: EvidenceStatus.CAPTURED, capturedMonotonicNs: 1n };
const record = create(TestRecordSchema, {
  testAttemptId: "one",
  test: { id: "tests/test_a.py::test_a" },
  outcome: TestOutcome.FAILED,
  devices: [{ serial: "a" }],
  calls: [{ seq: 1n, serial: "a", startedMonotonicNs: 5n, finishedMonotonicNs: 6n }],
  screens: [
    { evidence: { evidenceId: "in", serial: "a", image, imageSha256: "x", imageWidth: 1, imageHeight: 2 }, screen: { displayWidth: 10, displayHeight: 20 } },
    { evidence: { evidenceId: "out", serial: "a", image: { ...image, capturedMonotonicNs: 9n }, imageSha256: "y", imageWidth: 1, imageHeight: 2 } },
  ],
  pictures: [{ sha256: "x", jpeg: new Uint8Array([1, 2]) }],
  sources: [{ file: "tests/test_a.py", firstLine: 3, text: "</script><script>alert(1)</script>" }],
  log: [100n, 200n].map((receivedAtMs) => ({ receivedAtMs, sourceId: "s", kind: { case: "line" as const, value: { message: String(receivedAtMs) } } })),
  logSerials: { s: "a" },
});

const signal = new AbortController().signal;

it("reads what the daemon wrote", async () => {
  const text = Buffer.from(gzipSync(toBinary(TestRecordSchema, record))).toString("base64");
  expect(await unpack(`\n${text}\n`)).toEqual(record);
  await expect(unpack(text.slice(0, 40))).rejects.toThrow();
  await expect(unpack("@TAP_RECORD@")).rejects.toThrow();
});

it("shows which pictures are not in the file", () => {
  const [step] = runOf(record).steps;
  expect(step.before).toMatchObject({ evidenceId: "in", width: 1, displayWidth: 10, missing: "" });
  expect(step.after).toMatchObject({ evidenceId: "out", width: 0, missing: "It is not in this file" });
});

it("gives the view everything from the file", async () => {
  const access = accessTo(record);
  expect(access.picture("in")).toMatch(/^blob:/);
  expect(access.picture("in")).toBe(access.picture("in"));
  expect((await access.screen("in"))?.displayWidth).toBe(10);
  expect((await access.source("tests/test_a.py", signal)).parts[0].firstLine).toBe(3);
  await expect(access.source("other.py", signal)).rejects.toThrow("not in this file");
  const said = async (from: bigint, until: bigint) => (await access.log({ from, until }, false, signal)).rows.map((row) => row.message);
  expect(await said(0n, 0n)).toEqual(["100", "200"]);
  expect(await said(100n, 200n)).toEqual(["100"]);
});
