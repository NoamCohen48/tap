// What the page works out about the list of tests, without React.

import { outcomeMark, type Mark } from "@run/logic";
import { Activity, type TestItem } from "./gen/test_ui_pb";

export function mark(item: TestItem): Mark {
  if (item.activity === Activity.RUNNING) return "running";
  if (item.activity === Activity.QUEUED) return "queued";
  return outcomeMark(item.outcome);
}

export type Filter = "all" | "failed" | "passed" | "none";
export type Group = { file: string; tests: TestItem[] };

/** The tests that match, by file, in the runner's order. Every word must be in the id. */
export function grouped(tests: TestItem[], text: string, filter: Filter): Group[] {
  const words = text.toLowerCase().split(/\s+/).filter(Boolean);
  const groups = new Map<string, TestItem[]>();
  for (const test of tests) {
    const id = test.id.toLowerCase();
    if (!words.every((word) => id.includes(word))) continue;
    // By the last result, so that a test does not leave the list the moment it runs again.
    const result = outcomeMark(test.outcome);
    if (filter !== "all" && (result === "incomplete" ? "failed" : result === "skipped" ? "none" : result) !== filter) continue;
    const held = groups.get(test.file);
    if (held) held.push(test);
    else groups.set(test.file, [test]);
  }
  return [...groups].map(([file, found]) => ({ file, tests: found }));
}

export function counts(tests: TestItem[]): Record<Filter, number> {
  const found = { all: tests.length, failed: 0, passed: 0, none: 0 };
  for (const test of tests) {
    const result = outcomeMark(test.outcome);
    if (result === "failed" || result === "incomplete") found.failed++;
    else if (result === "passed") found.passed++;
    else found.none++;
  }
  return found;
}

/** The test the page shows: the one chosen, else the running one, else the first that failed, else the last that ran. */
export function opened(tests: TestItem[], picked: string, followed: string): TestItem | undefined {
  const last = tests.find((test) => test.id === followed);
  return (
    tests.find((test) => test.id === picked) ??
    tests.find((test) => mark(test) === "running") ??
    // The next test is about to start, so do not jump away and back.
    (tests.some((test) => mark(test) === "queued") ? last : undefined) ??
    tests.find((test) => mark(test) === "failed") ??
    last
  );
}
