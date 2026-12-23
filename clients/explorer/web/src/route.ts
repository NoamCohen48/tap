// Where cards sit, and arrows that go between the cards instead of behind them.

import type { Card, Edge } from "./graph";

export const CARD = { width: 140, height: 236, gapX: 92, gapY: 40 };
const MARGIN = { left: 108, top: 24, right: 48, bottom: 40 };
/** Where arrows touch a card, from its top; ways back use a lower point. */
const PORT = 84;
const BACK_PORT = 124;
const LANE_GAP = 6;

export const left = (card: Pick<Card, "column">) => MARGIN.left + card.column * (CARD.width + CARD.gapX);
export const top = (card: Pick<Card, "row">) => MARGIN.top + card.row * (CARD.height + CARD.gapY);
export const size = (columns: number, rows: number) => ({
  width: MARGIN.left + columns * (CARD.width + CARD.gapX) - CARD.gapX + MARGIN.right,
  height: MARGIN.top + rows * (CARD.height + CARD.gapY) - CARD.gapY + MARGIN.bottom,
});

/** The SVG path of one arrow; `offset` counts parallel lanes from the middle. */
export function path(edge: Edge, cards: Card[], offset = 0): string {
  const shift = offset * LANE_GAP;
  const to = cards.find((card) => card.screen.id === edge.to)!;
  const from = cards.find((card) => card.screen.id === edge.from);
  const yTo = top(to) + (edge.back ? BACK_PORT : PORT) + shift;
  if (!from) {
    const start = left(to) - (CARD.gapX * 2) / 3;
    return `M${start} ${yTo} L${left(to) - 6} ${yTo}`;
  }
  const yFrom = top(from) + (edge.back ? BACK_PORT : PORT) + shift;
  if (from.column === to.column) {
    const x = left(from) + CARD.width;
    const bend = x + CARD.gapX / 2 + shift;
    return `M${x} ${yFrom} C${bend} ${yFrom} ${bend} ${yTo} ${x + 6} ${yTo}`;
  }
  const step = to.column > from.column ? 1 : -1;
  const near = (card: Pick<Card, "column">) => left(card) + (step > 0 ? 0 : CARD.width);
  const far = (card: Pick<Card, "column">) => left(card) + (step > 0 ? CARD.width : 0);
  const curve = (x1: number, y1: number, x2: number, y2: number) => {
    const middle = (x1 + x2) / 2;
    return `C${middle} ${y1} ${middle} ${y2} ${x2} ${y2}`;
  };
  let x = far(from);
  let y = yFrom;
  let d = `M${x} ${y}`;
  for (let column = from.column + step; column !== to.column; column += step) {
    const part = (column - from.column) / (to.column - from.column);
    const pass = gap(cards.filter((card) => card.column === column), yFrom + (yTo - yFrom) * part) + shift;
    d += ` ${curve(x, y, near({ column }), pass)} L${far({ column })} ${pass}`;
    x = far({ column });
    y = pass;
  }
  return `${d} ${curve(x, y, near(to) - step * 6, yTo)}`;
}

/** The height nearest to `wanted` that no card of the column covers. */
function gap(column: Card[], wanted: number): number {
  const free = column.flatMap((card) => [top(card) - CARD.gapY / 2, top(card) + CARD.height + CARD.gapY / 2]);
  if (column.every((card) => wanted < top(card) - LANE_GAP || wanted > top(card) + CARD.height + LANE_GAP)) return wanted;
  return free.reduce((best, y) => (Math.abs(y - wanted) < Math.abs(best - wanted) ? y : best));
}
