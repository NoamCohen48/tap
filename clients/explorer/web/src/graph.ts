// From the daemon's map to what the page draws. Dialogs and menus fold into the screen they were
// opened from, so only whole screens get a card and a big app stays readable.

import type { AppMap, MapArrow, MapScreen } from "./gen/app_map_pb";
import { size } from "./route";

export type Card = {
  screen: MapScreen;
  /** The dialogs, menus and sheets opened from it. */
  inside: MapScreen[];
  /** Times the screen itself was seen, without its windows. */
  visits: number;
  /** The colours (`Paths`) of the devices that saw it or one of its windows. */
  paths: Set<string>;
  column: number;
  row: number;
};

/** All ways from one card to another, in or out of its folded windows. "" = from outside the app. */
export type Edge = {
  from: string;
  to: string;
  arrows: MapArrow[];
  paths: Set<string>;
  /** Every passage is uncertain. */
  uncertain: boolean;
  /** Leads no further from the start: drawn only when one of its ends is selected. */
  back: boolean;
};

export type Graph = { cards: Card[]; edges: Edge[]; columns: number; rows: number; cardOf: Map<string, string> };

/** Places every screen of `map`, and counts and connects what `shown`, a part of it, holds: a
 *  filter leaves each card where it was. */
export function graph(map: AppMap, shown = map, pathOf: (laneId: string) => string = (id) => id): Graph {
  const all = join(map, pathOf);
  const placed = place(all.cards, all.edges);
  if (shown === map) return { ...all, ...placed };
  const places = new Map(all.cards.map((card) => [card.screen.id, card]));
  const back = new Set(all.edges.filter((edge) => edge.back).map((edge) => `${edge.from}>${edge.to}`));
  const part = join(shown, pathOf);
  for (const card of part.cards) ({ column: card.column, row: card.row } = places.get(card.screen.id)!);
  for (const edge of part.edges) edge.back = back.has(`${edge.from}>${edge.to}`);
  return { ...part, ...placed };
}

function join(map: AppMap, pathOf: (laneId: string) => string): Pick<Graph, "cards" | "edges" | "cardOf"> {
  const known = new Set(map.screens.map((screen) => screen.id));
  const cardOf = new Map(map.screens.map((screen) => [screen.id, known.has(screen.overScreenId) ? screen.overScreenId : screen.id]));
  const cards = new Map<string, Card>();
  for (const screen of map.screens) {
    if (cardOf.get(screen.id) === screen.id) cards.set(screen.id, { screen, inside: [], visits: 0, paths: new Set(), column: 0, row: 0 });
  }
  for (const screen of map.screens) {
    const host = cardOf.get(screen.id)!;
    if (host !== screen.id) cards.get(host)?.inside.push(screen);
  }
  for (const lane of map.lanes) {
    for (const visit of lane.visits) {
      const card = cards.get(cardOf.get(visit.screenId) ?? "");
      if (!card) continue;
      if (card.screen.id === visit.screenId) card.visits++;
      card.paths.add(pathOf(lane.id));
    }
  }
  const edges = new Map<string, Edge>();
  for (const arrow of map.arrows) {
    const from = arrow.fromScreenId ? (cardOf.get(arrow.fromScreenId) ?? "") : "";
    const to = cardOf.get(arrow.toScreenId) ?? "";
    if (!to || from === to) continue;
    const key = `${from}>${to}`;
    const edge = edges.get(key) ?? { from, to, arrows: [], paths: new Set<string>(), uncertain: true, back: false };
    edge.arrows.push(arrow);
    for (const passage of arrow.passages) {
      edge.paths.add(pathOf(passage.laneId));
      if (!passage.uncertain) edge.uncertain = false;
    }
    edges.set(key, edge);
  }
  return { cards: [...cards.values()], edges: [...edges.values()], cardOf };
}

/** From left to right by distance from the start; rows keep a card near those that lead to it. */
function place(cards: Card[], edges: Edge[]): { columns: number; rows: number } {
  const byId = new Map(cards.map((card) => [card.screen.id, card]));
  const next = new Map<string, string[]>();
  for (const edge of edges) if (edge.from) next.set(edge.from, [...(next.get(edge.from) ?? []), edge.to]);
  const distance = new Map<string, number>();
  const starts = edges.filter((edge) => !edge.from).map((edge) => edge.to);
  // Screens no start leads to (a session that attached to a running app) start a walk of their own.
  for (const start of [...starts, ...cards.map((card) => card.screen.id)]) {
    if (distance.has(start)) continue;
    distance.set(start, 0);
    for (let queue = starts.includes(start) ? starts : [start], depth = 1; queue.length; depth++) {
      const found: string[] = [];
      for (const id of queue) {
        if (depth === 1) distance.set(id, 0);
        for (const to of next.get(id) ?? []) if (!distance.has(to)) distance.set(to, depth), found.push(to);
      }
      queue = found;
    }
  }
  const layers: Card[][] = [];
  const layer = (id: string) => distance.get(id) ?? 0;
  for (const card of cards) (layers[layer(card.screen.id)] ??= []).push(card);
  const height = foldAt(layers.map((list) => list.length));
  let columns = 0;
  layers.forEach((list, index) => {
    if (index > 0) {
      const before = (card: Card) => edges.filter((edge) => edge.to === card.screen.id && edge.from && layer(edge.from) === index - 1);
      const wanted = new Map(list.map((card) => [card, average(before(card).map((edge) => byId.get(edge.from)!.row))]));
      list.sort((a, b) => wanted.get(a)! - wanted.get(b)! || b.visits - a.visits);
    }
    // Neighbours in the order stay neighbours: the first ones share the top row.
    const wide = Math.ceil(list.length / height);
    list.forEach((card, position) => {
      card.column = columns + (position % wide);
      card.row = Math.floor(position / wide);
    });
    columns += wide;
  });
  const rows = Math.max(1, ...cards.map((card) => card.row + 1));
  // Short columns sit in the middle of the tallest one.
  for (let column = 0; column < columns; column++) {
    const list = cards.filter((card) => card.column === column);
    for (const card of list) card.row += (rows - list.length) / 2;
  }
  for (const edge of edges) edge.back = edge.from !== "" && layer(edge.to) <= layer(edge.from);
  return { columns, rows };
}

/** How many cards to stack before a column continues beside itself: what shows a wide window the
 *  biggest cards. Most apps open many screens from one, which would otherwise be one tall column. */
function foldAt(counts: number[]): number {
  const tallest = Math.max(1, ...counts);
  const scale = (height: number) => {
    const { width, height: tall } = size(counts.reduce((sum, count) => sum + Math.ceil(count / height), 0), Math.min(height, tallest));
    return Math.min(WINDOW.width / width, WINDOW.height / tall);
  };
  let best = tallest;
  for (let height = tallest - 1; height > 0; height--) if (scale(height) > scale(best)) best = height;
  return best;
}
const WINDOW = { width: 1400, height: 760 };

const average = (values: number[]) => (values.length ? values.reduce((sum, value) => sum + value, 0) / values.length : 0);

/** The shortest way to a screen from the start of the app, or null when no session began there. */
export function wayTo(map: AppMap, screenId: string): MapArrow[] | null {
  const via = new Map<string, MapArrow>();
  let queue = [""];
  while (queue.length && !via.has(screenId)) {
    const found: string[] = [];
    for (const from of queue) {
      for (const arrow of map.arrows) {
        if (arrow.fromScreenId !== from || via.has(arrow.toScreenId)) continue;
        via.set(arrow.toScreenId, arrow);
        found.push(arrow.toScreenId);
      }
    }
    queue = found;
  }
  const way: MapArrow[] = [];
  for (let at = screenId; at; at = way[0].fromScreenId) {
    const arrow = via.get(at);
    if (!arrow) return null;
    way.unshift(arrow);
  }
  return way;
}
