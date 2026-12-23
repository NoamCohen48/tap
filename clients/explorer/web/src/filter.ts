// Which part of a map to look at: one device, version, language or theme, or what the crawler did.

import { create } from "@bufbuild/protobuf";
import { AppMapSchema, type AppMap, type MapLane, type MapVisit } from "./gen/app_map_pb";
import type { AppVersion } from "./gen/evidence_pb";

const COLORS = 6;

/** Empty = all. */
export type Filter = { path: string; version: string; language: string; theme: string; walker: string };
export const ALL: Filter = { path: "", version: "", language: "", theme: "", walker: "" };

/** Devices that share one colour: each device path, or each device when a map has many paths. */
export type Path = { id: string; label: string; startedAtMs?: number; color: string };

export function paths(map: AppMap): Path[] {
  const color = (index: number) => `var(--lane-${(index % COLORS) + 1})`;
  if (map.lanes.length <= COLORS) {
    return map.lanes.map((lane, index) => ({
      id: lane.id,
      label: lane.serial,
      startedAtMs: map.lanes.some((other) => other !== lane && other.serial === lane.serial) ? Number(lane.startedAtMs) : undefined,
      color: color(index),
    }));
  }
  return [...new Set(map.lanes.map((lane) => lane.serial))].map((serial, index) => ({ id: serial, label: serial, color: color(index) }));
}

/** The `Path.id` of a lane. */
export function pathOf(map: AppMap): (laneId: string) => string {
  if (map.lanes.length <= COLORS) return (id) => id;
  const serials = new Map(map.lanes.map((lane) => [lane.id, lane.serial]));
  return (id) => serials.get(id) ?? id;
}

export const versionText = (version?: AppVersion) => (version ? version.name || String(version.code) : "");
const language = (visit: MapVisit) => visit.locales.split(",")[0];
const theme = (visit: MapVisit) => (visit.nightMode ? "Dark" : "Light");
const walker = (lane: MapLane) => (lane.crawled ? "Crawler" : "Tests and people");

/** What can be chosen: only what tells parts of this map apart. */
export function choices(map: AppMap): { versions: string[]; languages: string[]; themes: string[]; walkers: string[] } {
  const several = (values: Iterable<string>) => {
    const found = [...new Set(values)].filter(Boolean).sort((a, b) => a.localeCompare(b, undefined, { numeric: true }));
    return found.length > 1 ? found : [];
  };
  const visits = map.lanes.flatMap((lane) => lane.visits);
  return { versions: several(map.lanes.map((lane) => versionText(lane.appVersion))), languages: several(visits.map(language)), themes: several(visits.map(theme)), walkers: several(map.lanes.map(walker)) };
}

/** The screens no test and no person came to, in a map that has both. */
export function onlyCrawled(map: AppMap): Set<string> {
  const seen = (crawled: boolean) => map.lanes.filter((lane) => lane.crawled === crawled).flatMap((lane) => lane.visits.map((visit) => visit.screenId));
  const others = new Set(seen(false));
  return new Set(others.size ? seen(true).filter((id) => !others.has(id)) : []);
}

/** The map without the hidden screens and the windows opened from them. */
export function withoutHidden(map: AppMap): AppMap {
  const hidden = new Set(map.screens.filter((screen) => screen.hidden).map((screen) => screen.id));
  if (!hidden.size) return map;
  for (const screen of map.screens) if (hidden.has(screen.overScreenId)) hidden.add(screen.id);
  return create(AppMapSchema, {
    ...map,
    screens: map.screens.filter((screen) => !hidden.has(screen.id)),
    arrows: map.arrows.filter((arrow) => !hidden.has(arrow.fromScreenId) && !hidden.has(arrow.toScreenId)),
  });
}

/** The same screens, with only the visits and the ways taken in the chosen part. */
export function only(map: AppMap, filter: Filter): AppMap {
  if (Object.values(filter).every((value) => !value)) return map;
  const path = pathOf(map);
  const inLane = (lane: MapLane) => (!filter.path || path(lane.id) === filter.path) && (!filter.version || versionText(lane.appVersion) === filter.version) && (!filter.walker || walker(lane) === filter.walker);
  const inVisit = (visit: MapVisit) => (!filter.language || language(visit) === filter.language) && (!filter.theme || theme(visit) === filter.theme);
  const lanes = map.lanes.filter(inLane).map((lane) => ({ ...lane, visits: lane.visits.filter(inVisit) }));
  const kept = new Set(lanes.filter((lane) => lane.visits.length).map((lane) => lane.id));
  // A step belongs to the screen it was made on; a launch has none and follows its device.
  const left = new Set(map.lanes.flatMap((lane) => lane.visits.filter((visit) => visit.callSeq && !inVisit(visit)).map((visit) => `${lane.id}/${visit.callSeq}`)));
  return create(AppMapSchema, {
    ...map,
    lanes,
    arrows: map.arrows
      .map((arrow) => ({ ...arrow, passages: arrow.passages.filter((passage) => kept.has(passage.laneId) && !left.has(`${passage.laneId}/${passage.callSeq}`)) }))
      .filter((arrow) => arrow.passages.length),
  });
}
