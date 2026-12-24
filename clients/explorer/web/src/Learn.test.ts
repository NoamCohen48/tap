import { expect, it } from "vitest";
import { learnedFrom } from "./Learn";

it("says from where and since when a map learns", () => {
  expect(learnedFrom({ pictures: true, visits: 0 })).toBe("With pictures. Nothing was added yet.");
  expect(learnedFrom({ pictures: false, visits: 1, lastAddedAtMs: BigInt(Date.now()) })).toMatch(/^Without pictures\. 1 step, the last today /);
});
