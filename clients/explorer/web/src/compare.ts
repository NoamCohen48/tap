// Two sides of a comparison: what can be chosen, and what each card then says.

import type { MessageInitShape } from "@bufbuild/protobuf";
import { amount } from "./describe";
import { choices } from "./filter";
import { type AppMap, type CompareMapsResponse, type MapSideSchema, type SavedMap, type ScreenChange, ScreenChangeKind } from "./gen/app_map_pb";
import type { Session } from "./gen/explorer_pb";
import type { Graph } from "./graph";
import { pictureUrl } from "./urls";

/** A side is the value of a select: a connection, "map:NAME" or "map:NAME@VERSION". */
export type Sides = { before: string; after: string };

export const mapValue = (name: string, version = "") => `map:${name}${version && `@${version}`}`;
const mapOf = (value: string) => (value.startsWith("map:") ? value.slice(4).split("@") : undefined);

/** The side as `CompareMaps` takes it. */
export function side(value: string, packageName: string): MessageInitShape<typeof MapSideSchema> {
  const map = mapOf(value);
  return map ? { mapName: map[0], appVersion: map[1] ?? "" } : { selection: { connectionIds: [value] }, packageName };
}

/** What a person most likely wants to see next to `shown`, the drawn map; undefined when there is nothing. */
export function suggested(shown: string, map: AppMap, saved: SavedMap[], sessions: Session[]): Sides | undefined {
  const { versions } = choices(map);
  if (map.name && versions.length > 1) return { before: mapValue(map.name, versions.at(-2)), after: mapValue(map.name, versions.at(-1)) };
  const other = saved.find((one) => one.packageName === map.packageName && one.name !== map.name);
  const before = other ? mapValue(other.name) : sessions.find((one) => one.connectionId !== shown && one.packages.includes(map.packageName))?.connectionId;
  return before ? { before, after: shown } : undefined;
}

/** The colour a device path has: a path of both sides counts as the after one. */
export const sideOf = (result: CompareMapsResponse) => {
  const after = new Set(result.afterLaneIds);
  return (laneId: string) => (after.has(laneId) ? "after" : "before");
};

/** Where the picture of a step is: with the history, or in the saved map of its side. */
export function pictures(result: CompareMapsResponse, sides: Sides): (evidenceId?: string) => string | undefined {
  const of = sideOf(result);
  const names = new Map(result.map?.lanes.flatMap((lane) => lane.visits.map((visit) => [visit.evidenceId, mapOf(sides[of(lane.id) as keyof Sides])?.[0] ?? ""])));
  return (id) => pictureUrl(names.get(id ?? "") ?? "", id);
}

export const KINDS: Record<ScreenChangeKind, string> = {
  [ScreenChangeKind.UNSPECIFIED]: "",
  [ScreenChangeKind.NEW]: "New",
  [ScreenChangeKind.CHANGED]: "Changed",
  [ScreenChangeKind.NOT_REACHED]: "Not reached",
};
/** `evidenceId`: the step to draw the card with, so that a changed screen shows as it is now. */
export type Mark = { text: string; kind: ScreenChangeKind; evidenceId?: string };

/** What each card that differs says. A dialog that differs marks the card it is folded into. */
export function marks(changes: ScreenChange[], cardOf: Graph["cardOf"]): Map<string, Mark> {
  const found = new Map<string, Mark>();
  for (const change of changes) {
    const card = cardOf.get(change.screenId);
    if (card && card !== change.screenId && !found.has(card)) found.set(card, { text: "Changed inside", kind: ScreenChangeKind.CHANGED });
  }
  for (const change of changes) if (cardOf.get(change.screenId) === change.screenId) found.set(change.screenId, { text: KINDS[change.kind], kind: change.kind, evidenceId: change.afterEvidenceId });
  return found;
}

/** What a screen that is missing on one side means there, when that side was only learned. */
export function learnedOnly(result: CompareMapsResponse): string[] {
  const learned = new Set(result.map?.lanes.filter((lane) => lane.learned).map((lane) => lane.id));
  const only = (ids: string[]) => ids.length > 0 && ids.every((id) => learned.has(id));
  return [["before", result.beforeLaneIds] as const, ["after", result.afterLaneIds] as const]
    .filter(([, ids]) => only(ids))
    .map(([side]) => `The ${side} side was only learned from sessions as they came: a screen it does not have is one that nobody went to.`);
}

/** "2 new, 1 changed", or that nothing differs. */
export function summary(changes: ScreenChange[]): string {
  const count = (kind: ScreenChangeKind) => changes.filter((one) => one.kind === kind).length;
  const parts = [ScreenChangeKind.NEW, ScreenChangeKind.CHANGED, ScreenChangeKind.NOT_REACHED].filter(count);
  return parts.length ? `${amount(changes.length, "screen")} differ${changes.length === 1 ? "s" : ""}: ${parts.map((kind) => `${count(kind)} ${KINDS[kind].toLowerCase()}`).join(", ")}` : "No screen differs";
}
