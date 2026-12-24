import { create } from "@bufbuild/protobuf";
import { expect, it } from "vitest";
import { ALL, choices, hiddenIn, only, onlyCrawled, pathOf, paths, thinned, withoutHidden } from "./filter";
import { AppMapSchema } from "./gen/app_map_pb";
import { graph } from "./graph";
import { touches } from "./touches";

const passage = (laneId: string, callSeq: bigint) => ({ laneId, callSeq });
const map = create(AppMapSchema, {
  screens: [{ id: "home", states: [{ id: "home/1", causes: [{ passages: [passage("l1", 2n), passage("l2", 2n)] }] }, { id: "home/2", hidden: true, causes: [{ passages: [passage("l2", 2n)] }] }] }, { id: "cart" }, { id: "sheet", overScreenId: "cart" }, { id: "ad", hidden: true }, { id: "ad menu", overScreenId: "ad" }],
  arrows: [
    { toScreenId: "home", passages: [passage("l1", 1n), passage("l2", 1n)] },
    { fromScreenId: "home", toScreenId: "cart", passages: [passage("l1", 2n), passage("l2", 2n)] },
    { fromScreenId: "cart", toScreenId: "sheet", passages: [passage("l2", 3n)] },
    { fromScreenId: "home", toScreenId: "ad", passages: [passage("l1", 9n)] },
  ],
  lanes: [
    { id: "l1", serial: "phone", appVersion: { name: "1.9", code: 9n }, visits: [{ screenId: "home", callSeq: 2n, locales: "en-US,fr", look: "a", touchX: 10, touchY: 20, displayWidth: 100, displayHeight: 200, action: { operation: "tap", target: "Cart" } }, { screenId: "cart", callSeq: 4n, locales: "en-US,fr" }] },
    { id: "l2", serial: "phone", appVersion: { name: "1.10", code: 10n }, visits: [{ screenId: "home", callSeq: 2n, locales: "he", look: "a", touchX: 22, touchY: 41, displayWidth: 200, displayHeight: 400, action: { operation: "tap", target: "Cart" } }, { screenId: "cart", callSeq: 3n, locales: "en-US", nightMode: true }] },
  ],
});

it("offers only what tells parts of the map apart", () => {
  expect(choices(map)).toEqual({ versions: ["1.9", "1.10"], languages: ["en-US", "he"], themes: ["Dark", "Light"], walkers: [] });
  expect(choices(create(AppMapSchema, { lanes: [map.lanes[0]] }))).toEqual({ versions: [], languages: [], themes: [], walkers: [] });
});

it("shows one version without moving a card", () => {
  const whole = withoutHidden(map);
  const all = graph(whole);
  const old = graph(whole, only(whole, { ...ALL, version: "1.9" }));
  expect(old.cards.map((card) => [card.screen.id, card.column, card.row])).toEqual(all.cards.map((card) => [card.screen.id, card.column, card.row]));
  expect(old.edges.map((edge) => [edge.to, [...edge.paths]])).toEqual([["home", ["l1"]], ["cart", ["l1"]]]);
  expect(old.cards.map((card) => card.visits)).toEqual([1, 1]);
});

it("leaves out the steps made in another language", () => {
  const english = only(map, { ...ALL, language: "en-US" });
  expect(english.lanes.map((lane) => lane.visits.length)).toEqual([2, 1]);
  expect(english.arrows.find((arrow) => arrow.toScreenId === "cart")?.passages.map((one) => one.laneId)).toEqual(["l1"]);
  expect(english.arrows.find((arrow) => arrow.toScreenId === "sheet")?.passages).toHaveLength(1);
});

it("keeps the states that were seen in the chosen part", () => {
  const states = (version: string) => only(map, { ...ALL, version }).screens[0].states.map((state) => [state.id, state.causes[0].passages.length]);
  expect(states("1.9")).toEqual([["home/1", 1]]);
  expect(states("1.10")).toEqual([["home/1", 1], ["home/2", 1]]);
  expect(withoutHidden(map).screens[0].states.map((state) => state.id)).toEqual(["home/1"]);
  expect(hiddenIn(map)).toBe(2);
});

it("takes a hidden screen's windows and arrows with it", () => {
  const shown = withoutHidden(map);
  expect(shown.screens.map((screen) => screen.id)).toEqual(["home", "cart", "sheet"]);
  expect(shown.arrows).toHaveLength(3);
});

it("gives many paths of one device one colour", () => {
  expect(paths(map).map((path) => [path.id, path.label])).toEqual([["l1", "phone"], ["l2", "phone"]]);
  const many = create(AppMapSchema, { lanes: Array.from({ length: 7 }, (_, index) => ({ id: `l${index}`, serial: index ? "phone" : "tablet" })) });
  expect(paths(many).map((path) => path.id)).toEqual(["tablet", "phone"]);
  expect(pathOf(many)("l3")).toBe("phone");
});

it("puts the learned paths of a version together, newest first, and leaves the others as they were", () => {
  const learned = (id: string, name: string, startedAtMs: bigint) => ({ id, serial: "emulator", learned: true, startedAtMs, appVersion: { name }, visits: [{ screenId: "home" }] });
  const mixed = create(AppMapSchema, { lanes: [...map.lanes, learned("a", "1.9", 1n), learned("b", "2.0", 3n), learned("c", "1.9", 2n), ...Array.from({ length: 9 }, (_, index) => learned(`d${index}`, "2.0", 4n))] });
  expect(paths(mixed).map((path) => path.label)).toEqual(["phone", "phone", "Learned · 2.0 · 10 paths", "Learned · 1.9 · 2 paths"]);
  expect(["l1", "a", "c", "d3"].map(pathOf(mixed))).toEqual(["l1", "learned/1.9", "learned/1.9", "learned/2.0"]);
  expect(only(mixed, { ...ALL, path: "learned/1.9" }).lanes.map((lane) => lane.id)).toEqual(["a", "c"]);
  expect(thinned(mixed)).toBe(false);
  mixed.lanes[2].visits[0].afterCut = true;
  expect(thinned(mixed)).toBe(true);
});

it("counts the touches of an element together, also from displays of another size", () => {
  const found = touches(map, "a");
  expect(found).toMatchObject({ width: 100, height: 200, total: 2 });
  expect(found.places).toEqual([{ x: 10, y: 20, times: 2, what: "Tap “Cart”" }]);
});

it("tells what only the crawler found", () => {
  const visit = (screenId: string) => ({ screenId, callSeq: 1n });
  const both = create(AppMapSchema, { lanes: [{ id: "l1", visits: [visit("home")] }, { id: "l2", crawled: true, visits: [visit("home"), visit("about")] }] });
  expect(choices(both).walkers).toEqual(["Crawler", "Tests and people"]);
  expect([...onlyCrawled(both)]).toEqual(["about"]);
  expect(only(both, { ...ALL, walker: "Crawler" }).lanes.map((lane) => lane.id)).toEqual(["l2"]);
  expect(onlyCrawled(create(AppMapSchema, { lanes: [both.lanes[1]] })).size).toBe(0);
});
