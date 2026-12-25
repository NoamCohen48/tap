// The screen before and after each action, as the back end keeps it: far longer than the video.
// Pure helpers, so the pair view and the storyboard agree.

import type { Action } from "./activity";
import { frameOffset } from "@parts/format";
import { PictureSource, type ActionPictures, type ScreenPicture } from "./gen/watcher_pb";

/** How long after a call ends its "after" picture may still arrive (it is taken up to 1 s later). */
export const ARRIVES_MS = 4_000;

export const pictureUrl = (picture: ScreenPicture) => `/pictures/${encodeURIComponent(picture.id)}`;

/** Whether the two pictures look different; undefined while one is missing. */
export const screenChanged = (pictures: ActionPictures | undefined): boolean | undefined => pictures?.changed;

/** Whether a missing picture of [action] may still be on its way. */
export function mayArrive(action: Action, now: number): boolean {
  return now - Number(action.event.atEpochMs) - Number(action.event.durationMs) < ARRIVES_MS;
}

/** "0.2 s before it started" for a frame of the video; the driver's own pictures are exact. */
export function pictureTaken(picture: ScreenPicture, side: "before" | "after"): string {
  if (picture.source === PictureSource.EVIDENCE) return "taken by the driver";
  return frameOffset(Number(picture.offsetMs), side === "before" ? "started" : "ended");
}

/**
 * The storyboard: actions with a picture. Without [all], only the ones that tell the story: the
 * screen changed, or the action failed.
 */
export function storyActions(actions: Action[], pictures: ReadonlyMap<string, ActionPictures>, all: boolean): Action[] {
  return actions.filter((action) => {
    const found = pictures.get(action.key);
    if (!found?.before && !found?.after) return false;
    return all || action.failed || screenChanged(found) !== false;
  });
}
