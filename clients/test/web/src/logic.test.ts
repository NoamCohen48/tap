import { create } from "@bufbuild/protobuf";
import { describe, expect, it } from "vitest";
import { ErrorCode } from "./gen/command_pb";
import { ScreenNodeSchema } from "./gen/device_pb";
import { LoggedEventSchema } from "./gen/event_log_pb";
import { MatchMode, NodeSchema, SelectorSchema, TextProperty } from "./gen/selector_pb";
import { TestOutcome } from "./gen/test_pb";
import { Activity, AttemptSchema, StepSchema, TestItemSchema } from "./gen/test_ui_pb";
import { counts, elementAt, failureLine, grouped, mark, opened, openingStep, pythonSelector, sourceOf, stepWindow, withoutPackage } from "./logic";

const test = (id: string, outcome = TestOutcome.UNSPECIFIED, activity = Activity.NONE) => create(TestItemSchema, { id, file: id.split("::")[0], outcome, activity });

const step = (at: number, bad = false, serial = "a") =>
  create(StepSchema, {
    event: create(LoggedEventSchema, { seq: BigInt(at), atEpochMs: BigInt(at * 100), serial, ...(bad && { error: { code: ErrorCode.ERR_WAIT_TIMEOUT } }) }),
  });

describe("the list", () => {
  const tests = [test("a.py::test_pay", TestOutcome.PASSED), test("b.py::test_pay", TestOutcome.FAILED), test("a.py::test_cart", TestOutcome.INCOMPLETE), test("b.py::test_new")];

  it("groups by file and finds by every word", () => {
    expect(grouped(tests, "", "all").map((g) => [g.file, g.tests.length])).toEqual([["a.py", 2], ["b.py", 2]]);
    expect(grouped(tests, "PAY b.py", "all").flatMap((g) => g.tests.map((t) => t.id))).toEqual(["b.py::test_pay"]);
  });

  it("counts a test that did not finish as failed, as the filter does", () => {
    expect(counts(tests)).toEqual({ all: 4, failed: 2, passed: 1, none: 1 });
    expect(grouped(tests, "", "failed").flatMap((g) => g.tests)).toHaveLength(2);
  });

  it("keeps a failed test under Failed while it runs again", () => {
    const again = test("a.py::t", TestOutcome.FAILED, Activity.RUNNING);
    expect(mark(again)).toBe("running");
    expect(grouped([again], "", "failed")).toHaveLength(1);
  });
});

describe("the test to open", () => {
  const { PASSED, FAILED, UNSPECIFIED } = TestOutcome;
  const id = (tests: ReturnType<typeof test>[], picked = "", followed = "") => opened(tests, picked, followed)?.id;

  it("is the chosen one, whatever runs", () => {
    expect(id([test("a", PASSED), test("b", UNSPECIFIED, Activity.RUNNING)], "a")).toBe("a");
  });

  it("follows a run when none is chosen, and ends at the first that failed", () => {
    expect(id([test("a"), test("b")])).toBeUndefined();
    expect(id([test("a", FAILED), test("b", UNSPECIFIED, Activity.RUNNING)])).toBe("b");
    expect(id([test("a", FAILED), test("b", PASSED), test("c", UNSPECIFIED, Activity.QUEUED)], "", "b")).toBe("b");
    expect(id([test("a", FAILED), test("b", PASSED)], "", "b")).toBe("a");
    expect(id([test("a", PASSED), test("b", PASSED)], "", "b")).toBe("b");
  });
});

describe("the step to open", () => {
  it("is the failing one, the last without one, the newest while running", () => {
    const steps = [step(1, true), step(2, true), step(3)];
    expect(openingStep(create(AttemptSchema, { steps, outcome: TestOutcome.FAILED }))).toBe(1);
    expect(openingStep(create(AttemptSchema, { steps, outcome: TestOutcome.PASSED }))).toBe(2);
    expect(openingStep(create(AttemptSchema, { steps, running: true }))).toBe(2);
    expect(openingStep(create(AttemptSchema, {}))).toBe(-1);
  });
});

describe("the line for a failure", () => {
  const source = [{ file: "tests/test_a.py", line: 7, function: "test_a" }];
  const event = create(LoggedEventSchema, {
    source,
    error: { code: ErrorCode.ERR_WAIT_TIMEOUT, message: "not yet" },
    call: { case: "command", value: { op: { case: "waitVisible", value: { selector: { node: { kind: { case: "resource", value: { name: "pay" } } } } } } } },
  });
  const line = (raisedAt: number) => failureLine(create(AttemptSchema, { steps: [{ event }, step(2)], failure: { message: "node { x }\nmore", source: [{ ...source[0], line: raisedAt }] } }));

  it("is the call's own words when the call failed the test", () => {
    expect(line(7)).toBe('Wait for res("pay") – not yet');
  });

  it("is the error's first line when something else did", () => {
    expect(line(9)).toBe("node { x }");
  });
});

it("ends a step's log where the next step on that device starts", () => {
  const attempt = create(AttemptSchema, { steps: [step(1), step(2, false, "b"), step(3)] });
  expect(stepWindow(attempt, 0)).toEqual({ from: 100n, until: 300n });
  expect(stepWindow(attempt, 2)).toEqual({ from: 300n, until: 0n });
});

it("shows the helper's line first, then the test's", () => {
  const made = create(StepSchema, { event: { source: [{ file: "pages.py", line: 5 }, { file: "test.py", line: 9 }] } });
  expect(sourceOf(made, 0)?.file).toBe("pages.py");
  expect(sourceOf(made, 1)?.file).toBe("test.py");
  expect(sourceOf(step(1), 0)).toBeUndefined();
});

it("takes the smallest element at a point, and of two equal ones the one that takes input", () => {
  const box = (left: number, top: number, right: number, bottom: number, interactive = false) => create(ScreenNodeSchema, { bounds: { left, top, right, bottom }, interactive });
  const nodes = [box(0, 0, 100, 100), box(10, 10, 50, 50, true), box(10, 10, 50, 50)];
  expect(elementAt(nodes, 20, 20)).toBe(1);
  expect(elementAt(nodes, 80, 80)).toBe(0);
  expect(elementAt(nodes, 200, 20)).toBe(-1);
});

describe("a selector as Python", () => {
  const match = (property: TextProperty, value: string, mode = MatchMode.MATCH_EXACT) => create(NodeSchema, { kind: { case: "match", value: { property, value, mode } } });
  const res = create(NodeSchema, { kind: { case: "resource", value: { name: "pay" } } });

  it("writes resources, texts and picks, and leaves the app's package to the app", () => {
    expect(pythonSelector(create(SelectorSchema, { node: res }))).toBe('res("pay")');
    const all = create(NodeSchema, { kind: { case: "allOf", value: { nodes: [res, match(TextProperty.PROPERTY_TEXT, 'Say "hi"'), match(TextProperty.PROPERTY_PACKAGE_NAME, "com.shop")] } } });
    expect(pythonSelector(create(SelectorSchema, { node: all }))).toBe('res("pay") & text("Say \\"hi\\"")');
    expect(pythonSelector(create(SelectorSchema, { node: all, pick: { case: "at", value: { index: 2 } } }))).toBe('(res("pay") & text("Say \\"hi\\"")).at(2)');
  });

  it("gives nothing for what it cannot write", () => {
    expect(pythonSelector(create(SelectorSchema, { node: match(TextProperty.PROPERTY_TEXT, "P", MatchMode.MATCH_CONTAINS) }))).toBeUndefined();
    expect(pythonSelector(undefined)).toBeUndefined();
  });
});

it("leaves the app's package out of a row, but never the whole selector", () => {
  expect(withoutPackage('res("pay") & pkg("com.shop") → text("a") & pkg("com.shop")')).toBe('res("pay") → text("a")');
  expect(withoutPackage('pkg("com.shop")')).toBe('pkg("com.shop")');
});
