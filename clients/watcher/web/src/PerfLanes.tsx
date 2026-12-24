// The lanes under a scrubber: frame time, memory and CPU of the captured app, on the same time
// axis as the video. Drawn inside the track, so a click on a spike shows that moment.

import { useMemo, useState, type RefObject } from "react";
import { amount, columns, nearest, type Column, type Lane, type Point } from "./perf";

/** The scrubber without lanes, and what each lane adds to it. */
export const TRACK_PX = 32;
export const LANE_PX = 38;
const HEIGHT = LANE_PX - 4;
/** Room above the highest value. */
const TOP = 3;

type Props = {
  lanes: Lane[];
  /** Where a point sits on the visible track, 0 to 1; outside: not shown. */
  fraction: (point: Point) => number;
  /** Changes whenever [fraction] or the points do. */
  version: string;
  /** The playhead on the visible track. */
  head: number;
  track: RefObject<HTMLElement | null>;
};

export function PerfLanes({ lanes, fraction, version, head, track }: Props) {
  const [hover, setHover] = useState<number>();
  const drawn = useMemo(
    () =>
      lanes.map((lane) => {
        const found = columns(lane.points, fraction);
        return { lane, found, max: Math.max(...found.map((column) => column.point.value), 0), late: lane.kind === "frames" ? lateIn(lane.points, fraction) : 0 };
      }),
    // fraction is a new function every render; version says when it means something else.
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [version],
  );
  const at = hover ?? head;
  return (
    <div
      className="lanes"
      onPointerMove={(event) => {
        const box = track.current?.getBoundingClientRect();
        if (box) setHover((event.clientX - box.left) / box.width);
      }}
      onPointerLeave={() => setHover(undefined)}
    >
      {drawn.map(({ lane, found, max, late }) => {
        const here = nearest(found, at);
        return (
          <div key={lane.kind} className="lane" role="img" aria-label={`${lane.label}: ${found.length ? `up to ${amount(lane, max)}` : "no samples here"}${late ? `, ${late} late frames` : ""}`}>
            <svg viewBox={`0 0 1000 ${HEIGHT}`} preserveAspectRatio="none" aria-hidden="true">
              {lane.kind === "frames" ? (
                <>
                  <path className="bars" d={bars(found.filter((column) => !column.late), max)} />
                  <path className="bars late" d={bars(found.filter((column) => column.late), max)} />
                </>
              ) : (
                <path className="line" d={line(found, max)} />
              )}
            </svg>
            <span className="lane-label">
              <span>
                {lane.label}
                {late > 0 && <span className="late">{late} late</span>}
              </span>
              <span>
                {here && <strong className={here.late ? "late" : undefined}>{amount(lane, here.point.value)}</strong>}
                {found.length > 0 && ` max ${amount(lane, max)}`}
              </span>
            </span>
          </div>
        );
      })}
      {hover !== undefined && hover >= 0 && hover <= 1 && <div className="crosshair" style={{ left: `${hover * 100}%` }} />}
      {head >= 0 && head <= 1 && <div className="lane-head" style={{ left: `${head * 100}%` }} />}
    </div>
  );
}

function lateIn(points: Point[], fraction: (point: Point) => number): number {
  let count = 0;
  for (const point of points) {
    if (!point.late) continue;
    const at = fraction(point);
    if (at >= 0 && at <= 1) count++;
  }
  return count;
}

const y = (value: number, max: number) => (max > 0 ? HEIGHT - (value / max) * (HEIGHT - TOP) : HEIGHT).toFixed(1);
const x = (column: Column) => (column.at * 1000).toFixed(1);

function bars(found: Column[], max: number): string {
  return found.map((column) => `M${x(column)} ${HEIGHT}V${y(column.point.value, max)}`).join("");
}

/** Joined samples; a pause much longer than usual (no capture ran) breaks the line. */
function line(found: Column[], max: number): string {
  const gaps = found.slice(1).map((column, index) => column.at - found[index].at).sort((a, b) => a - b);
  const usual = gaps[Math.floor(gaps.length / 2)] ?? 0;
  return found
    .map((column, index) => {
      const joined = index > 0 && column.at - found[index - 1].at <= Math.max(usual * 5, 0.01);
      // A lone sample still shows: a line of no length with round ends is a dot.
      return `${joined ? "L" : "M"}${x(column)} ${y(column.point.value, max)}${joined ? "" : "h0"}`;
    })
    .join("");
}
