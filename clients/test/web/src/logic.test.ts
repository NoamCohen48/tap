import { create } from "@bufbuild/protobuf";
import { describe, expect, it } from "vitest";
import { TestOutcome } from "@gen/test_pb";
import { Activity, TestItemSchema } from "./gen/test_ui_pb";
import { counts, grouped, mark, opened } from "./logic";

const test = (id: string, outcome = TestOutcome.UNSPECIFIED, activity = Activity.NONE) => create(TestItemSchema, { id, file: id.split("::")[0], outcome, activity });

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
