import { describe, expect, it } from "vitest";
import { parseHash } from "./route";

describe("parseHash", () => {
  it.each([
    ["", "live", ""],
    ["#/live/emulator-5554", "live", "emulator-5554"],
    ["#/live/10.0.0.2%3A5555", "live", "10.0.0.2:5555"],
    ["#/library", "library", ""],
    ["#/live/%", "live", ""],
  ])("%s", (hash, view, serial) => expect(parseHash(hash)).toEqual({ view, serial }));
});
