import { create } from "@bufbuild/protobuf";
import { describe, expect, it } from "vitest";
import { AppMapSchema, type AppMap } from "./gen/app_map_pb";
import { graph, wayTo } from "./graph";

const screen = (id: string, overScreenId = "") => ({ id, name: id, overScreenId, smallWindow: overScreenId !== "" });
const arrow = (fromScreenId: string, toScreenId: string, laneId = "l1", uncertain = false) => ({
  fromScreenId,
  toScreenId,
  action: { operation: "tap", target: `to ${toScreenId}` },
  passages: [{ laneId, callSeq: 1n, uncertain }],
});
const map = (value: Parameters<typeof create<typeof AppMapSchema>>[1]): AppMap => create(AppMapSchema, value);

const shop = map({
  screens: [screen("home"), screen("menu", "home"), screen("settings"), screen("cart"), screen("paid")],
  arrows: [arrow("", "home"), arrow("home", "menu"), arrow("menu", "settings"), arrow("home", "cart"), arrow("cart", "paid", "l2", true), arrow("settings", "home")],
  lanes: [{ id: "l1", visits: [{ screenId: "home" }, { screenId: "menu" }, { screenId: "settings" }] }, { id: "l2", visits: [{ screenId: "cart" }] }],
});

describe("graph", () => {
  it("folds a menu into the screen it opened from, with its arrows and visits", () => {
    const { cards, edges } = graph(shop);
    expect(cards.map((card) => card.screen.id)).toEqual(["home", "settings", "cart", "paid"]);
    expect(cards[0].inside.map((inside) => inside.id)).toEqual(["menu"]);
    expect(cards[0].visits).toBe(1);
    expect(edges.map((edge) => `${edge.from}>${edge.to}`)).toEqual([">home", "home>settings", "home>cart", "cart>paid", "settings>home"]);
  });

  it("puts screens in columns by distance from the start and marks the ways back", () => {
    const { cards, edges, columns } = graph(shop);
    const column = Object.fromEntries(cards.map((card) => [card.screen.id, card.column]));
    expect(column.home).toBe(0);
    expect(Math.min(column.settings, column.cart)).toBeGreaterThan(column.home);
    expect(Math.max(column.settings, column.cart)).toBeLessThan(column.paid);
    expect(column.paid).toBe(columns - 1);
    expect(edges.filter((edge) => edge.back).map((edge) => edge.from)).toEqual(["settings"]);
    expect(edges.filter((edge) => edge.uncertain).map((edge) => edge.to)).toEqual(["paid"]);
  });

  it("gives no two cards one place, also without a start and with loops", () => {
    const loop = graph(map({ screens: [screen("a"), screen("b"), screen("c"), screen("d")], arrows: [arrow("a", "b"), arrow("b", "a"), arrow("c", "b")] }));
    const places = loop.cards.map((card) => `${card.column}/${card.row}`);
    expect(new Set(places).size).toBe(4);
  });

  it("continues a tall column beside itself instead of shrinking the map", () => {
    const ids = Array.from({ length: 12 }, (_, index) => `s${index}`);
    const wide = graph(map({ screens: [screen("home"), ...ids.map((id) => screen(id))], arrows: [arrow("", "home"), ...ids.map((id) => arrow("home", id))] }));
    expect(wide.rows).toBeLessThan(6);
    expect(new Set(wide.cards.map((card) => `${card.column}/${card.row}`)).size).toBe(13);
    expect(wide.edges.some((edge) => edge.back)).toBe(false);
  });

  it("draws an empty map and a dialog whose screen is unknown", () => {
    expect(graph(map({})).cards).toEqual([]);
    const alone = graph(map({ screens: [{ id: "x", name: "x", smallWindow: true, overScreenId: "gone" }] }));
    expect(alone.cards.map((card) => card.screen.id)).toEqual(["x"]);
  });
});

describe("wayTo", () => {
  it("is the shortest way from the start, through folded menus", () => {
    expect(wayTo(shop, "settings")?.map((step) => step.toScreenId)).toEqual(["home", "menu", "settings"]);
    expect(wayTo(shop, "home")).toHaveLength(1);
  });

  it("is null when no session began at the start", () => {
    expect(wayTo(map({ screens: [screen("a"), screen("b")], arrows: [arrow("a", "b")] }), "b")).toBeNull();
  });
});
