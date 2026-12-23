import { create } from "@bufbuild/protobuf";
import { expect, it } from "vitest";
import { MapScreenSchema } from "./gen/app_map_pb";
import type { Card, Edge } from "./graph";
import { CARD, path, top } from "./route";

const card = (id: string, column: number, row: number): Card => ({ screen: create(MapScreenSchema, { id }), inside: [], visits: 1, lanes: new Set(), column, row });
const edge = (from: string, to: string, back = false): Edge => ({ from, to, arrows: [], lanes: new Set(), uncertain: false, back });

it("passes between the cards of the columns it crosses", () => {
  const cards = [card("a", 0, 0), card("b", 1, 0), card("c", 2, 0)];
  const flat = path(edge("a", "c"), cards).match(/L[\d.]+ ([\d.]+)/);
  expect(Number(flat![1])).toBe(top(cards[1]) - CARD.gapY / 2);
});

it("draws every kind of arrow without a hole in it", () => {
  const cards = [card("a", 0, 0), card("b", 0, 1), card("c", 1, 0.5)];
  for (const way of [edge("", "a"), edge("a", "b", true), edge("a", "c"), edge("c", "a", true)]) {
    expect(path(way, cards, 1)).toMatch(/^M[^NU]+$/);
  }
});
