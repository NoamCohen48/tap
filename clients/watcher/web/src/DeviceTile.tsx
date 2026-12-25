// One device on the wall or in the device pane: its live screen, and under it (never over it)
// the last calls, who holds it, how it goes and the step it runs. A failure stays on the tile,
// and says what failed, until the device is opened.

import { memo, useContext, useEffect, useRef, useState, type RefObject } from "react";
import type { Action } from "./activity";
import { errorText } from "./api";
import { failureLine, readout, recent, type FleetDevice } from "./fleet";
import { plural } from "@parts/format";
import { store, usePageVisible } from "./hooks";
import * as Icon from "./icons";
import { ratioStyle } from "./ActionPictures";
import { ScreensContext } from "./screens";
import { TestLabel } from "./TestLabel";
import { DrawPacer, Player, type PlayerOptions } from "./video";

/**
 * A tile draws at its own size, and all tiles share one drawing budget, so many screens slow
 * each other down before they slow the page. The opened device's stage is not paced.
 */
const TILE_PLAYER: PlayerOptions = { fit: true, pacer: new DrawPacer() };

/**
 * Whether [element] is on screen in a visible tab. A tile scrolled out of view or in a hidden
 * tab stops decoding; it picks up again from the newest key frame the hub keeps.
 */
function useShown(element: RefObject<HTMLElement | null>): boolean {
  const [inView, setInView] = useState(true);
  const visible = usePageVisible();
  useEffect(() => {
    const target = element.current;
    if (!target || typeof IntersectionObserver === "undefined") return;
    const observer = new IntersectionObserver(([entry]) => setInView(entry.isIntersecting), { rootMargin: "100px" });
    observer.observe(target);
    return () => observer.disconnect();
  }, [element]);
  return inView && visible;
}

type ScreenProps = { serial: string; label: string; onShape: (landscape: boolean) => void };

/** The device's screen, live, from the wall's shared stream (see [ScreensContext]). */
export function TileScreen({ serial, label, onShape }: ScreenProps) {
  const hub = useContext(ScreensContext);
  const canvas = useRef<HTMLCanvasElement>(null);
  const box = useRef<HTMLDivElement>(null);
  const [view, setView] = useState({ empty: true, error: "", width: 0, height: 0 });
  const shown = useShown(box);
  useEffect(() => {
    if (!canvas.current || !hub || !shown) return;
    const player = new Player(canvas.current, (message) => setView((current) => ({ ...current, error: message })), undefined, TILE_PLAYER);
    const show = (screen: ReturnType<typeof hub.get>) => {
      let error = screen.error;
      try {
        if (!screen.buffer.empty) player.live(screen.buffer);
      } catch (failure) {
        error = errorText(failure);
      }
      const header = screen.buffer.header;
      const next = { empty: screen.buffer.empty, error, width: header?.width ?? 0, height: header?.height ?? 0 };
      setView((current) => (current.empty === next.empty && current.error === next.error && current.width === next.width && current.height === next.height ? current : next));
    };
    show(hub.get(serial));
    const unsubscribe = hub.subscribe(serial, show);
    return () => {
      unsubscribe();
      player.stop();
    };
  }, [hub, serial, shown]);
  const landscape = view.width > view.height;
  useEffect(() => onShape(landscape), [landscape, onShape]);
  return (
    <div className={`phone${view.empty ? (view.error ? " blank" : " waiting") : ""}`} ref={box} style={ratioStyle(view.width, view.height)}>
      <canvas ref={canvas} aria-label={label} hidden={view.empty} />
      {view.error && view.empty && <p title={view.error}>No video</p>}
    </div>
  );
}

type Props = {
  /** Everything the tile shows, as text: the tile re-renders only when it changes. */
  sig: string;
  entry: FleetDevice;
  now: number;
  /** When the watcher or the daemon went out of reach, while it is. */
  lostAt?: number;
  /** The device's failures the viewer has not looked at. */
  unseen: Action[];
  /** Stream the screen (the wall's "Live screens" switch). */
  live: boolean;
  recording: boolean;
  /** "wall": a large screen over a full caption; "pane": a small one beside three lines. */
  size: "wall" | "pane";
  current?: boolean;
  onOpen: (serial: string) => void;
  /** Told whether the screen is landscape, once its video says so (the wall widens it). */
  onShape?: (serial: string, landscape: boolean) => void;
};

const labelOf = (connectionId: string) => store.label(connectionId);
const ownerOf = (entry: FleetDevice) => (entry.owner ? store.label(entry.owner.clientConnectionId) : "");

function TileImpl({ entry, now, lostAt, unseen, live, recording, size, current, onOpen, onShape }: Props) {
  const [landscape, setLandscape] = useState(false);
  const serial = entry.serial;
  useEffect(() => onShape?.(serial, landscape), [serial, landscape, onShape]);
  const wall = size === "wall";
  const said = readout(entry, now, lostAt);
  const failure = failureLine(entry, unseen, now, labelOf);
  const owner = ownerOf(entry);
  const label = `${entry.name}${entry.twin ? ` ${entry.serial}` : ""}, ${entry.state.text}. ${said.step}${said.outcome ? `. ${said.outcome}` : ""}${failure ? `. ${plural(unseen.length, "new failure")}: ${failure.what}, ${failure.when}` : ""}`;
  // A device without a screen is one line of text in the pane; the opened one shows it beside.
  const picture = wall || (entry.streamable && !current);
  return (
    <button
      className={`tile ${size} tone-${entry.state.tone}${failure ? " unseen" : ""}${landscape && wall ? " landscape" : ""}`}
      aria-current={current || undefined}
      aria-label={label}
      title={`${entry.name} (${entry.serial})${owner ? `, ${owner}` : ""}`}
      data-unseen={unseen.length || undefined}
      onClick={() => onOpen(entry.serial)}
    >
      {!picture ? null : live && entry.streamable && !current ? (
        <TileScreen serial={entry.serial} label={`${entry.name} screen`} onShape={setLandscape} />
      ) : (
        <span className="phone blank" style={ratioStyle()}>
          {wall && <span>{current ? "Open" : entry.streamable ? "Screens are off" : entry.state.text}</span>}
        </span>
      )}
      <span className="caption">
        {wall && (
          <span className="strip" aria-hidden="true">
            {recent(entry.activity).map((call) => (
              <i key={call.key} className={call.failed ? "failed" : undefined} />
            ))}
          </span>
        )}
        <span className="tile-name">
          <b>{entry.name}</b>
          {recording && <span className="rec-tag">REC</span>}
          {unseen.length > 1 && (
            <span className="tile-count" title="Failures since you last opened this device">
              {unseen.length}
            </span>
          )}
        </span>
        {entry.twin && <span className="tile-serial">{entry.serial}</span>}
        {wall && owner && (
          <span className="tile-owner">
            <TestLabel label={owner} />
          </span>
        )}
        {failure && (
          <span className="tile-failure">
            <Icon.Alert />
            <span>{failure.what}</span> <time>{failure.when}</time>
          </span>
        )}
        {!(failure?.latest || (!wall && failure)) && (said.outcome || !said.quiet || !wall) && (
          <span className={`tile-outcome ${said.tone}`}>
            {said.tone === "ok" ? <Icon.Check /> : said.tone === "bad" ? <Icon.Alert /> : said.tone ? <span className="dot" /> : null}
            <span>{said.outcome || entry.state.text}</span>
          </span>
        )}
        {(wall || !said.quiet) && <span className={`tile-step${said.quiet ? " quiet" : ""}`}>{said.step}</span>}
      </span>
    </button>
  );
}

/** What a tile shows at [now], as one string: its memo key. */
export function tileSig(entry: FleetDevice, now: number, unseen: Action[], lostAt?: number): string {
  const said = readout(entry, now, lostAt);
  const failure = failureLine(entry, unseen, now, labelOf);
  return [entry.name, entry.twin, entry.state.text, entry.state.tone, entry.streamable, said.step, said.quiet, said.outcome, said.tone, ownerOf(entry), unseen.length, failure?.what ?? "", failure?.when ?? "", failure?.latest ?? "", entry.activity.actions.at(-1)?.key ?? ""].join("\u0000");
}

export const DeviceTile = memo(
  TileImpl,
  (a, b) => a.sig === b.sig && a.live === b.live && a.recording === b.recording && a.size === b.size && a.current === b.current && a.onOpen === b.onOpen && a.onShape === b.onShape,
);
