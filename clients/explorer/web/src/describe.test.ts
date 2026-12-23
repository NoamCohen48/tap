import { create } from "@bufbuild/protobuf";
import { expect, it } from "vitest";
import { action, times, whyNot } from "./describe";
import { MapActionSchema, UnopenedReason } from "./gen/app_map_pb";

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
