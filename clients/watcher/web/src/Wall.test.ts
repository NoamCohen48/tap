import { expect, it, vi } from "vitest";
import { wallLayout } from "./Wall";

vi.mock("./api", () => ({ api: {} }));

it("makes a few screens larger than many", () => {
  expect(wallLayout(2, 1800, 1000).tile).toBe(380);
  expect(wallLayout(4, 1800, 1000).tile).toBe(300);
});

it("fits every tile without scrolling while they stay readable, then scrolls", () => {
  const { columns, tile } = wallLayout(10, 1800, 1000);
  const rows = Math.ceil(10 / columns);
  expect(rows * (tile * (19.5 / 9) + 150) + 20 * (rows - 1)).toBeLessThanOrEqual(1000);
  expect(wallLayout(12, 390, 700)).toEqual({ columns: 2, tile: 185 });
});
