// The wall beside an opened device. Drag its edge: narrow, it is a list of every device with a
// small live screen and what it does; wide, it is the wall again. The width is remembered per
// browser, and never takes the room the screen and the actions need.

import { useCallback, useEffect, useLayoutEffect, useRef, useState, type PointerEvent as ReactPointerEvent } from "react";
import { DeviceTile, tileSig } from "./DeviceTile";
import type { FleetDevice } from "./fleet";
import { plural } from "@parts/format";
import { store } from "./hooks";
import { reveal } from "./scroll";

const WIDTH_KEY = "tap-watcher.pane-width";
export const PANE_MIN = 168;
export const PANE_MAX = 720;
/** At this width the pane shows wall tiles (full captions) instead of the compact ones. */
const WALL_TILES = 380;
const NARROW = 200;
const WIDE = 520;
/** What the pane leaves the rest of the window: the action list and a usable screen. */
const LEAVE = 400 + 480;

/** The widest the pane may be in a window [windowWidth] wide. */
export function paneLimit(windowWidth: number): number {
  return Math.max(PANE_MIN, Math.min(PANE_MAX, windowWidth - LEAVE));
}

function useWindowWidth(): number {
  const [width, setWidth] = useState(() => globalThis.innerWidth ?? 1440);
  useEffect(() => {
    const onResize = () => setWidth(window.innerWidth);
    window.addEventListener("resize", onResize);
    return () => window.removeEventListener("resize", onResize);
  }, []);
  return width;
}

function storedWidth(): number {
  try {
    const value = Number(globalThis.localStorage?.getItem(WIDTH_KEY));
    return value >= PANE_MIN && value <= PANE_MAX ? value : NARROW;
  } catch {
    return NARROW;
  }
}

type Props = {
  devices: FleetDevice[];
  current: string;
  now: number;
  /** When the watcher or the daemon went out of reach, while it is. */
  lostAt?: number;
  live: boolean;
  /** Serials the back end is recording. */
  recording: Set<string>;
  onOpen: (serial: string) => void;
  onWidth: (width: number) => void;
};

export function FleetPane({ devices, current, now, lostAt, live, recording, onOpen, onWidth }: Props) {
  const [stored, setWidthState] = useState(storedWidth);
  const limit = paneLimit(useWindowWidth());
  const width = Math.min(stored, limit);
  const scroller = useRef<HTMLDivElement>(null);
  const drag = useRef<{ x: number; width: number }>(undefined);
  const setWidth = useCallback((next: number) => {
    const clamped = Math.round(Math.max(PANE_MIN, Math.min(paneLimit(window.innerWidth), next)));
    setWidthState(clamped);
    try {
      globalThis.localStorage?.setItem(WIDTH_KEY, String(clamped));
    } catch {
      // Not remembered in a private window.
    }
  }, []);
  useEffect(() => onWidth(width), [width, onWidth]);
  // The opened device's tile stays in view, so the pane shows where you are.
  useEffect(() => {
    reveal(scroller.current, scroller.current?.querySelector(".tile[aria-current]"));
  }, [current]);

  // Failures on devices scrolled out of the pane: said at the edge they are behind.
  const [hidden, setHidden] = useState({ above: 0, below: 0 });
  const measure = useCallback(() => {
    const box = scroller.current;
    if (!box) return;
    const { top, bottom } = box.getBoundingClientRect();
    const next = { above: 0, below: 0 };
    for (const tile of box.querySelectorAll<HTMLElement>("[data-unseen]")) {
      const at = tile.getBoundingClientRect();
      if (at.bottom < top + 24) next.above += Number(tile.dataset.unseen);
      else if (at.top > bottom - 24) next.below += Number(tile.dataset.unseen);
    }
    setHidden((last) => (last.above === next.above && last.below === next.below ? last : next));
  }, []);
  // After every render: a failure or a device may have come or gone.
  useLayoutEffect(measure);
  const show = (dir: "above" | "below") => {
    const box = scroller.current;
    if (!box) return;
    const { top, bottom } = box.getBoundingClientRect();
    const tiles = [...box.querySelectorAll<HTMLElement>("[data-unseen]")];
    reveal(box, dir === "above" ? tiles.findLast((tile) => tile.getBoundingClientRect().bottom < top + 24) : tiles.find((tile) => tile.getBoundingClientRect().top > bottom - 24), "center");
  };

  const onDown = (event: ReactPointerEvent<HTMLDivElement>) => {
    drag.current = { x: event.clientX, width };
    event.currentTarget.setPointerCapture(event.pointerId);
  };
  const onMove = (event: ReactPointerEvent<HTMLDivElement>) => {
    if (drag.current) setWidth(drag.current.width + event.clientX - drag.current.x);
  };
  const onUp = () => (drag.current = undefined);
  const size = width >= WALL_TILES ? "wall" : "pane";

  return (
    <nav className={`fleet-pane ${size}`} aria-label="Devices">
      {hidden.above > 0 && (
        <button className="button alarm fleet-hidden above" onClick={() => show("above")}>
          {plural(hidden.above, "new failure")} above
        </button>
      )}
      {hidden.below > 0 && (
        <button className="button alarm fleet-hidden below" onClick={() => show("below")}>
          {plural(hidden.below, "new failure")} below
        </button>
      )}
      <div className="fleet-scroll" ref={scroller} onScroll={measure}>
        <div className="fleet-grid">
          {devices.map((entry) => (
            <DeviceTile key={entry.serial} sig={tileSig(entry, now, store.unseen(entry.serial), lostAt)} entry={entry} now={now} lostAt={lostAt} unseen={store.unseen(entry.serial)} live={live} recording={recording.has(entry.serial)} size={size} current={entry.serial === current} onOpen={onOpen} />
          ))}
        </div>
      </div>
      <div
        className="fleet-resize"
        role="separator"
        aria-orientation="vertical"
        aria-label="Device pane width"
        aria-valuemin={PANE_MIN}
        aria-valuemax={limit}
        aria-valuenow={width}
        tabIndex={0}
        title="Drag to resize; double-click to switch between a column and the wall"
        onPointerDown={onDown}
        onPointerMove={onMove}
        onPointerUp={onUp}
        onPointerCancel={onUp}
        onDoubleClick={() => setWidth(width >= WALL_TILES ? NARROW : WIDE)}
        onKeyDown={(event) => {
          if (event.key === "ArrowLeft" || event.key === "ArrowRight") {
            event.preventDefault();
            event.stopPropagation();
            setWidth(width + (event.key === "ArrowLeft" ? -40 : 40));
          }
        }}
      />
    </nav>
  );
}
