import { create } from "@bufbuild/protobuf";
import { expect, it } from "vitest";
import { learnedOnly, marks, pictures, side, sideOf, suggested, summary } from "./compare";
import { AppMapSchema, CompareMapsResponseSchema, SavedMapSchema, ScreenChangeKind } from "./gen/app_map_pb";
import { SessionSchema } from "./gen/explorer_pb";

const lane = (id: string, version: string, evidenceId: string) => ({ id, appVersion: { name: version }, visits: [{ screenId: "home", evidenceId }] });
const shop = create(AppMapSchema, { name: "shop", packageName: "a.shop", lanes: [lane("l1", "1.9", "e1"), lane("l2", "1.10", "e2")] });

it("names a map, a version in it, or a session", () => {
  expect(side("map:shop@1.9", "a.shop")).toEqual({ mapName: "shop", appVersion: "1.9" });
  expect(side("map:shop", "a.shop")).toEqual({ mapName: "shop", appVersion: "" });
  expect(side("c1", "a.shop")).toEqual({ selection: { connectionIds: ["c1"] }, packageName: "a.shop" });
});

it("suggests the last two versions, else another map or session of the app", () => {
  expect(suggested("map:shop", shop, [], [])).toEqual({ before: "map:shop@1.9", after: "map:shop@1.10" });
  const session = create(AppMapSchema, { packageName: "a.shop" });
  const saved = [create(SavedMapSchema, { name: "notes", packageName: "a.notes" }), create(SavedMapSchema, { name: "shop", packageName: "a.shop" })];
  expect(suggested("c1", session, saved, [])).toEqual({ before: "map:shop", after: "c1" });
  const sessions = ["c1", "c2"].map((connectionId) => create(SessionSchema, { connectionId, packages: ["a.shop"] }));
  expect(suggested("c1", session, [], sessions)).toEqual({ before: "c2", after: "c1" });
  expect(suggested("c1", session, [], [sessions[0]])).toBeUndefined();
});

it("finds each picture on its side", () => {
  const result = create(CompareMapsResponseSchema, { map: shop, beforeLaneIds: ["l1", "l2"], afterLaneIds: ["l2"] });
  expect(["l1", "l2"].map(sideOf(result))).toEqual(["before", "after"]);
  const picture = pictures(result, { before: "map:shop@1.9", after: "c1" });
  expect([picture("e1"), picture("e2"), picture("")]).toEqual(["/maps/shop/pictures/e1", "/pictures/e2", ""]);
});

it("says when a side was only learned", () => {
  const map = create(AppMapSchema, { lanes: [{ id: "l1" }, { id: "l2", learned: true }, { id: "l3", learned: true }] });
  const said = (beforeLaneIds: string[], afterLaneIds: string[]) => learnedOnly(create(CompareMapsResponseSchema, { map, beforeLaneIds, afterLaneIds }));
  expect(said(["l1", "l2"], ["l3"])).toEqual([expect.stringContaining("The after side was only learned")]);
  expect(said(["l1", "l2"], [])).toEqual([]);
});

it("marks a card by its own change before that of its dialogs", () => {
  const change = (screenId: string, kind: ScreenChangeKind) => ({ screenId, kind });
  const { changes } = create(CompareMapsResponseSchema, {
    changes: [change("menu", ScreenChangeKind.NEW), change("home", ScreenChangeKind.CHANGED), change("sheet", ScreenChangeKind.NEW), change("help", ScreenChangeKind.NOT_REACHED)],
  });
  const cardOf = new Map([["home", "home"], ["menu", "home"], ["cart", "cart"], ["sheet", "cart"], ["help", "help"]]);
  expect([...marks(changes, cardOf)].map(([id, mark]) => `${id}: ${mark.text}`)).toEqual(["home: Changed", "cart: Changed inside", "help: Not reached"]);
  expect(summary(changes)).toBe("4 screens differ: 2 new, 1 changed, 1 not reached");
  expect(summary([])).toBe("No screen differs");
});
