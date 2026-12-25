// Every device the page knows, in a stable order, and what its tile says: the state in words,
// the step it runs (or ran last) and how that went. Pure, so the wall and the device pane agree.

import { endedMs, type Action, type DeviceActivity } from "./activity";
import { summary } from "@parts/describe";
import { ago, clock, duration } from "@parts/format";
import type { ConnectionEntry } from "./gen/client_connection_pb";
import { testName } from "@parts/names";
import { DeviceState, type DeviceEntry } from "./gen/device_pb";

export type Tone = "run" | "idle" | "free" | "warn";

export type FleetDevice = {
  serial: string;
  /** The model when the daemon reports it ("Pixel 7"), else the serial. */
  name: string;
  /** Another device has the same name: the tile adds the serial. */
  twin: boolean;
  device?: DeviceEntry;
  owner?: ConnectionEntry;
  activity: DeviceActivity;
  state: { text: string; tone: Tone };
  /** False when there is no screen to stream: offline, unauthorized, or not in the inventory. */
  streamable: boolean;
};

export type Readout = {
  /** The step, in full; the tile wraps it to two lines. */
  step: string;
  /** No step: the text says why ("No connection holds this device"). */
  quiet: boolean;
  /** "running 3.2 s", "took 0.4 s", "NOT_FOUND 12 s ago"; [tone] says which mark goes with it. */
  outcome: string;
  tone: "run" | "slow" | "ok" | "bad" | "";
};

/** A step running this long is shown as slow: most calls end in well under a second. */
export const SLOW_MS = 10_000;

const UNAVAILABLE: Record<number, string> = {
  [DeviceState.DEVICE_OFFLINE]: "Offline",
  [DeviceState.DEVICE_UNAUTHORIZED]: "Unauthorized",
};

/**
 * The inventory plus any serial a connection attached, sorted by name then serial. The order
 * never follows state, so a tile stays where it is while its device runs, fails and idles.
 */
export function fleet(devices: DeviceEntry[], connections: Iterable<ConnectionEntry>, activity: (serial: string) => DeviceActivity, owner: (serial: string) => ConnectionEntry | undefined): FleetDevice[] {
  const serials = new Map<string, DeviceEntry | undefined>(devices.map((device) => [device.serial, device]));
  for (const connection of connections) {
    for (const attached of connection.attachedDevices) if (!serials.has(attached.serial)) serials.set(attached.serial, undefined);
  }
  const named = new Map<string, number>();
  for (const [serial, device] of serials) {
    const name = device?.properties?.model || serial;
    named.set(name, (named.get(name) ?? 0) + 1);
  }
  return [...serials]
    .map(([serial, device]): FleetDevice => {
      const held = owner(serial);
      const unavailable = device ? UNAVAILABLE[device.state] : undefined;
      const state: FleetDevice["state"] = unavailable
        ? { text: unavailable, tone: device?.state === DeviceState.DEVICE_UNAUTHORIZED ? "warn" : "free" }
        : device?.state === DeviceState.DEVICE_QUARANTINED
          ? { text: "Quarantined", tone: "warn" }
          : held
            ? activity(serial).running
              ? { text: "Running", tone: "run" }
              : { text: "In use", tone: "idle" }
            : { text: "Free", tone: "free" };
      const name = device?.properties?.model || serial;
      return { serial, name, twin: named.get(name)! > 1, device, owner: held, activity: activity(serial), state, streamable: Boolean(device) && !unavailable };
    })
    .sort((a, b) => a.name.localeCompare(b.name) || a.serial.localeCompare(b.serial));
}

/** Not worth a tile: no screen, nobody uses it and nothing on it to look at. */
export const idleOffline = (entry: FleetDevice, unseen: number): boolean => !entry.streamable && !entry.owner && unseen === 0;

/**
 * What a tile says under the screen. With the watcher or the daemon out of reach since [lostAt],
 * nothing is known to run any more: it says when the device was last seen instead.
 */
export function readout(entry: FleetDevice, now: number, lostAt?: number): Readout {
  const said = current(entry, now);
  if (lostAt === undefined || said.quiet) return said;
  return { ...said, outcome: `last seen ${clock(lostAt)}`, tone: "" };
}

function current(entry: FleetDevice, now: number): Readout {
  const { device, activity } = entry;
  if (device && UNAVAILABLE[device.state]) return { step: device.state === DeviceState.DEVICE_UNAUTHORIZED ? "Accept the USB debugging prompt on the device" : "Not connected to adb", quiet: true, outcome: "", tone: "" };
  if (device?.state === DeviceState.DEVICE_QUARANTINED && !entry.owner) return { step: device.quarantineReason || "Quarantined by the daemon", quiet: true, outcome: "", tone: "" };
  const running = activity.running;
  if (running) {
    const ms = Math.max(0, now - running.sinceMs);
    const slow = ms >= SLOW_MS;
    return { step: running.summary, quiet: false, outcome: `${slow ? "slow, " : ""}running ${duration(ms / 1000)}`, tone: slow ? "slow" : "run" };
  }
  const last = activity.actions.at(-1);
  if (!last) return { step: entry.owner ? "Attached, no calls yet" : "No connection holds this device", quiet: true, outcome: "", tone: "" };
  const took = duration(Number(last.event.durationMs) / 1000);
  const when = ago(last.event.atEpochMs, now);
  const step = summary({ ...last.described, outcome: "" });
  if (last.failed) return { step, quiet: false, outcome: `${last.described.outcome} ${when}`, tone: "bad" };
  return { step, quiet: !entry.owner, outcome: entry.owner ? `took ${took}` : `last call ${when}`, tone: entry.owner ? "ok" : "" };
}

/** The newest unseen failure in a few words: what failed, and when. */
export type FailureLine = {
  /** The error while the connection that failed is still the one on the tile; else its test. */
  what: string;
  when: string;
  /** Nothing happened since, so the tile's outcome would say the same again. */
  latest: boolean;
};

export function failureLine(entry: FleetDevice, unseen: Action[], now: number, label: (connectionId: string) => string): FailureLine | undefined {
  const newest = unseen.at(-1);
  if (!newest) return undefined;
  const { running, actions } = entry.activity;
  const showing = entry.owner?.clientConnectionId ?? newest.connectionId;
  const latest = !running && actions.at(-1) === newest;
  return { what: showing === newest.connectionId ? newest.described.outcome : `${testName(label(newest.connectionId)).name} failed`, when: ago(endedMs(newest), now), latest };
}

/** The last calls as a strip of marks, oldest first: whether a run went well at a glance. */
export function recent(activity: DeviceActivity, count = 24): { key: string; failed: boolean }[] {
  return activity.actions.slice(-count).map(({ key, failed }) => ({ key, failed }));
}
