import { create } from "@bufbuild/protobuf";
import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it, vi } from "vitest";
import { ActionHead, BeforeAfter } from "./ActionPictures";
import type { Action } from "./activity";
import { ActionPicturesSchema, PictureSource, type ActionPictures } from "./gen/watcher_pb";
import { receiveDevice, type DeviceStores } from "./hooks";
import { LogStore } from "./log";
import { PerfStore } from "./perf";
import { ARRIVES_MS, mayArrive, pictureTaken, storyActions } from "./pictures";
import { FrameBuffer } from "./video";

vi.mock("./api", () => ({ api: {} }));

function action(key: string, failed = false): Action {
  return {
    key,
    failed,
    described: { verb: "Tap", target: 'text("Save")', input: "", outcome: failed ? "NOT_FOUND" : "" },
    event: { atEpochMs: 1_000n, durationMs: 500n, videoTaps: [{ xFraction: 0.5, yFraction: 0.25, displayWidth: 90, displayHeight: 195 }] },
  } as unknown as Action;
}

function taken(seq: number, changed: boolean | undefined): ActionPictures {
  const side = (id: string, offsetMs: bigint) => ({ id, width: 90, height: 195, source: PictureSource.VIDEO, offsetMs });
  return create(ActionPicturesSchema, { clientConnectionId: "c1", eventSeq: BigInt(seq), before: side(`b${seq}`, -200n), after: changed === undefined ? undefined : side(`a${seq}`, 700n), changed });
}

const kept = new Map([
  ["c1:1", taken(1, true)],
  ["c1:2", taken(2, false)],
  ["c1:3", taken(3, false)],
  ["c1:4", taken(4, undefined)],
]);

describe("action pictures", () => {
  it("tells the story with what changed the screen or failed", () => {
    const actions = [action("c1:1"), action("c1:2"), action("c1:3", true), action("c1:4"), action("c1:5")];
    expect(storyActions(actions, kept, false).map((entry) => entry.key)).toEqual(["c1:1", "c1:3", "c1:4"]);
    expect(storyActions(actions, kept, true).map((entry) => entry.key)).toEqual(["c1:1", "c1:2", "c1:3", "c1:4"]);
  });

  it("waits for a picture only as long as one may come", () => {
    expect(mayArrive(action("a"), 1_500 + ARRIVES_MS - 1)).toBe(true);
    expect(mayArrive(action("a"), 1_500 + ARRIVES_MS)).toBe(false);
  });

  it("says when each picture was seen", () => {
    expect(pictureTaken(kept.get("c1:1")!.before!, "before")).toBe("0.2 s before it started");
    expect(pictureTaken({ ...kept.get("c1:1")!.before!, source: PictureSource.EVIDENCE }, "before")).toBe("taken by the driver");
  });

  it("shows the pair, where it touched, and that nothing changed", () => {
    const show = (key: string) => renderToStaticMarkup(createElement(BeforeAfter, { action: action(key), pictures: kept }));
    const changed = show("c1:1");
    expect(changed).toContain('src="/pictures/b1"');
    expect(changed).toContain('src="/pictures/a1"');
    expect(changed).toContain('cx="45" cy="48.75"');
    const head = (key: string) => renderToStaticMarkup(createElement(ActionHead, { action: action(key), pictures: kept.get(key), measured: "", replaying: false, onStopReplay: () => {}, onCopy: () => {}, onStep: () => {} }));
    expect(head("c1:1")).not.toContain("no change on screen");
    expect(head("c1:2")).toContain("no change on screen");
    expect(show("c1:9")).toContain("No pictures of this action");
  });

  it("files a pushed pair under its action, the newer one replacing the older", () => {
    const stores: DeviceStores = { serial: "s", buffer: new FrameBuffer(), log: new LogStore(), perf: new PerfStore(), pictures: new Map() };
    expect(receiveDevice(stores, { case: "pictures", value: taken(4, undefined) }, false)).toBe("pictures");
    receiveDevice(stores, { case: "pictures", value: taken(4, true) }, false);
    expect(stores.pictures.size).toBe(1);
    expect(stores.pictures.get("c1:4")?.after?.id).toBe("a4");
    expect(receiveDevice(stores, { case: "videoError", value: "off" }, false)).toBeUndefined();
  });
});
