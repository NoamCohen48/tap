// Where a look of a screen was touched.

import { action } from "./describe";
import type { AppMap } from "./gen/app_map_pb";

/** One element, or one bare point, with the touches it got. In pixels of the display. */
export type Touched = { x: number; y: number; times: number; what: string };
export type Touches = { width: number; height: number; places: Touched[]; total: number };

export function touches(map: AppMap, look: string): Touches {
  const found: Touches = { width: 0, height: 0, places: [], total: 0 };
  const byElement = new Map<string, Touched>();
  for (const visit of map.lanes.flatMap((lane) => lane.visits)) {
    if (visit.look !== look || visit.touchX === undefined || visit.touchY === undefined || !visit.displayWidth) continue;
    found.width ||= visit.displayWidth;
    found.height ||= visit.displayHeight;
    // Displays of other sizes are drawn on the first one's: a look has one layout.
    const x = (visit.touchX / visit.displayWidth) * found.width;
    const y = (visit.touchY / visit.displayHeight) * found.height;
    const what = action(visit.action);
    const key = `${what}/${Math.round(x / 24)}/${Math.round(y / 24)}`;
    const place = byElement.get(key);
    if (place) place.times++;
    else byElement.set(key, { x, y, times: 1, what });
    found.total++;
  }
  found.places = [...byElement.values()].sort((a, b) => b.times - a.times);
  return found;
}
