import { create } from "@bufbuild/protobuf";
import { expect, it, vi } from "vitest";
import { WatchHierarchyResponseSchema, VideoHeaderSchema } from "./gen/watch_pb";
import { hierarchyAt } from "./hierarchy";

vi.mock("./api", () => ({}));

it("uses recent samples from the frame's daemon clock during replay", () => {
  const header = create(VideoHeaderSchema, { clockId: "old", width: 360, height: 800 });
  const first = create(WatchHierarchyResponseSchema, { clockId: "old", hostMonotonicNs: 500n, width: 720, height: 1600 });
  const later = create(WatchHierarchyResponseSchema, { ...first, hostMonotonicNs: 700n });
  const restarted = create(WatchHierarchyResponseSchema, { ...first, clockId: "new", hostMonotonicNs: 600n });
  const samples = [first, later, restarted];

  expect(hierarchyAt(samples, header, 499n)).toBeUndefined();
  expect(hierarchyAt(samples, header, 650n)).toBe(first);
  expect(hierarchyAt(samples, header, 2_000_000_000n)).toBeUndefined();
  expect(hierarchyAt(samples, header)).toBe(later);
  expect(hierarchyAt(samples, { ...header, width: 800, height: 360 })).toBeUndefined();
});
