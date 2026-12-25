// The wall: every device at once, each tile as large as the window allows. Opening a tile
// investigates that device; the wall then stays beside it as the device pane.

import { useCallback, useEffect, useRef, useState, type CSSProperties } from "react";
import { DeviceTile, tileSig } from "./DeviceTile";
import { idleOffline, readout, type FleetDevice } from "./fleet";
import { plural } from "@parts/format";
import { store } from "./hooks";
import * as Icon from "./icons";

type Props = {
  devices: FleetDevice[];
  /** The inventory is in (until then an empty wall is loading). */
  listed: boolean;
  now: number;
  /** When the watcher or the daemon went out of reach, while it is. */
  lostAt?: number;
  live: boolean;
  /** Serials the back end is recording. */
  recording: Set<string>;
  onLive: (live: boolean) => void;
  onOpen: (serial: string) => void;
};

const GAP = 20;
/** The caption under each screen: the last calls, name, holder, a failure, how it goes, two lines of step. */
const CAPTION = 150;
/** The serial, under the name of devices that share one. */
const SERIAL = 19;
const MIN_TILE = 152;
const MAX_TILE = 300;
/** A wall of up to [FEW] screens has the room for larger ones. */
const FEW = 3;
const MAX_TILE_FEW = 380;
/** The line of offline devices under the tiles. */
const OFFLINE = 60;
const PHONE = 19.5 / 9;

/**
 * The column count and tile width that fit [count] tiles in [width] × [height] without
 * scrolling, or, when none fits at [MIN_TILE], as many columns of it as the width holds. A
 * landscape screen takes two columns, so [wide] of the tiles count twice.
 */
export function wallLayout(count: number, width: number, height: number, wide = 0, caption = CAPTION): { columns: number; tile: number } {
  const slots = count + wide;
  const widest = slots <= FEW ? MAX_TILE_FEW : MAX_TILE;
  let best = { columns: 1, tile: 0 };
  for (let columns = wide ? 2 : 1; columns <= Math.max(1, slots); columns++) {
    const rows = Math.ceil(slots / columns);
    const byWidth = (width - GAP * (columns - 1)) / columns;
    const byHeight = ((height - GAP * (rows - 1)) / rows - caption) / PHONE;
    const tile = Math.min(byWidth, byHeight, widest);
    if (tile >= MIN_TILE && tile > best.tile) best = { columns, tile };
  }
  if (best.tile) return { columns: best.columns, tile: Math.floor(best.tile) };
  const columns = Math.max(wide ? 2 : 1, Math.min(slots, Math.floor((width + GAP) / (MIN_TILE + GAP))));
  return { columns, tile: Math.floor(Math.min(widest, (width - GAP * (columns - 1)) / columns)) };
}

export function Wall({ devices, listed, now, lostAt, live, recording, onLive, onOpen }: Props) {
  const box = useRef<HTMLDivElement>(null);
  const [size, setSize] = useState({ width: 1200, height: 800 });
  useEffect(() => {
    const element = box.current;
    if (!element) return;
    const observer = new ResizeObserver(([entry]) => setSize({ width: entry.contentRect.width, height: entry.contentRect.height }));
    observer.observe(element);
    return () => observer.disconnect();
  }, []);
  // Which screens are landscape (a tablet, a rotated phone): known once their video starts.
  const [landscape, setLandscape] = useState<ReadonlySet<string>>(new Set());
  const onShape = useCallback((serial: string, wide: boolean) => {
    setLandscape((current) => {
      if (current.has(serial) === wide) return current;
      const next = new Set(current);
      if (wide) next.add(serial);
      else next.delete(serial);
      return next;
    });
  }, []);
  const offline = devices.filter((entry) => idleOffline(entry, store.unseen(entry.serial).length));
  const tiles = offline.length ? devices.filter((entry) => !offline.includes(entry)) : devices;
  const wide = tiles.filter((entry) => landscape.has(entry.serial)).length;
  const caption = tiles.some((entry) => entry.twin) ? CAPTION + SERIAL : CAPTION;
  const layout = wallLayout(tiles.length, size.width, size.height - (offline.length ? OFFLINE : 0), wide, caption);
  const unseen = devices.reduce((total, entry) => total + store.unseen(entry.serial).length, 0);
  const held = devices.filter((entry) => entry.owner).length;
  const failing = devices.filter((entry) => store.unseen(entry.serial).length > 0);
  const newestUnseen = failing
    .flatMap((entry) => store.unseen(entry.serial).map((action) => ({ serial: entry.serial, at: action.event.atEpochMs })))
    .sort((a, b) => Number(b.at - a.at))[0];

  return (
    <section className="wall" aria-label="All devices">
      <div className="wall-bar">
        <h1>Devices</h1>
        {devices.length > 0 && (
          <p>
            {plural(devices.length, "device")}, {held} in use
          </p>
        )}
        <span className="spacer" />
        {unseen > 0 && newestUnseen && (
          <button className="button alarm" onClick={() => onOpen(newestUnseen.serial)} title="Open the device with the newest failure you have not seen">
            <Icon.Alert /> {plural(unseen, "new failure")} on {failing.length === 1 ? failing[0].name : plural(failing.length, "device")}
          </button>
        )}
        <label className="switch" title="Streaming every screen runs a video encoder on every device">
          <input type="checkbox" role="switch" checked={live} onChange={(event) => onLive(event.target.checked)} /> Live screens
        </label>
      </div>
      <div className="wall-scroll" ref={box}>
        {devices.length ? (
          <>
          <div className="wall-grid" style={{ gridTemplateColumns: `repeat(${layout.columns}, ${layout.tile}px)`, "--caption": `${caption}px` } as CSSProperties}>
            {tiles.map((entry) => (
              <DeviceTile key={entry.serial} sig={tileSig(entry, now, store.unseen(entry.serial), lostAt)} entry={entry} now={now} lostAt={lostAt} unseen={store.unseen(entry.serial)} live={live} recording={recording.has(entry.serial)} size="wall" onOpen={onOpen} onShape={onShape} />
            ))}
          </div>
          {offline.length > 0 && (
            <ul className="offline" aria-label="Offline devices">
              {offline.map((entry) => (
                <li key={entry.serial}>
                  <button onClick={() => onOpen(entry.serial)} title={`${entry.serial}: ${readout(entry, now).step}`}>
                    <b>{entry.name}</b> {entry.twin && entry.serial} {entry.state.text}
                  </button>
                </li>
              ))}
            </ul>
          )}
          </>
        ) : listed ? (
          <div className="view-empty">
            <Icon.Phone />
            <h3>No devices yet</h3>
            <p>
              Start an emulator, or connect a phone with USB debugging on. It appears here by itself once <code>adb devices</code> lists it.
            </p>
          </div>
        ) : (
          <div className="wall-grid" aria-hidden="true" style={{ gridTemplateColumns: "repeat(auto-fill, 220px)" }}>
            {[0, 1, 2].map((slot) => (
              <span key={slot} className="phone waiting" />
            ))}
          </div>
        )}
      </div>
    </section>
  );
}
