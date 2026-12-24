import { create } from "@bufbuild/protobuf";
import { expect, it } from "vitest";
import { action, after, shows, times, whyNot } from "./describe";
import { MapActionSchema, MapStateCauseSchema, MapStateSchema, UnopenedReason } from "./gen/app_map_pb";

const said = (operation: string, target = "") => action(create(MapActionSchema, { operation, target }));

it("says what moved the app in plain words", () => {
  expect(said("tap", "Pay")).toBe("Tap “Pay”");
  expect(said("press_key", "Back")).toBe("Press Back");
  expect(said("press_key", "key=ENTER")).toBe("Press ENTER");
  expect(said("cold_launch", "com.example")).toBe("Launch");
  expect(said("tap_outside_panel")).toBe("Tap outside panel");
  expect(action(undefined)).toBe("By itself");
  expect([1, 2, 5].map(times)).toEqual(["once", "twice", "5 times"]);
});

it("says why the crawler left something alone", () => {
  expect(whyNot({ reason: UnopenedReason.HELD, detail: "it pays or orders: “pay”" })).toBe("Left alone: it pays or orders: “pay”");
  expect(whyNot({ reason: UnopenedReason.NOT_REACHED, detail: "" })).toBe("The crawl ended first");
});

it("says what a screen showed, and what led to it without the value", () => {
  const signs = ["says “Wrong password”", "“Save” is disabled", "a", "b"].map((summary) => ({ summary }));
  expect(shows(create(MapStateSchema, { signs: signs.slice(0, 2) }))).toBe("Says “Wrong password”, “Save” is disabled");
  expect(shows(create(MapStateSchema, { signs }))).toBe("Says “Wrong password”, “Save” is disabled, a and 1 more");
  const names = new Map([["note", "Note"]]);
  const cause = (fromScreenId: string, filled: string[] = []) => after(create(MapStateCauseSchema, { fromScreenId, filled, action: { operation: "tap", target: "OK" } }), "login", names);
  expect(cause("login", ["Name", "Password"])).toBe("Tap “OK” with a value in “Name”, “Password”");
  expect(cause("note")).toBe("Tap “OK” on Note");
  expect(cause("")).toBe("Tap “OK”");
});
