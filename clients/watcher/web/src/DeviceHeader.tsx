// Above the opened device's screen: which device this is, its state and who holds it, the way
// back to the wall and to the previous or next device, and the keyboard shortcuts.

import { useEffect, useRef } from "react";
import type { FleetDevice } from "./fleet";
import { plural } from "@parts/format";
import { store } from "./hooks";
import * as Icon from "./icons";
import { TestLabel } from "./TestLabel";

type Props = {
  entry?: FleetDevice;
  serial: string;
  /** Devices on the wall, for "2 of 10". */
  count: number;
  index: number;
  failures: number;
  /** The next or previous failure. */
  onFailure: (dir: 1 | -1) => void;
  /** Failures this viewer has not looked at, and showing the oldest of them. */
  unseen: number;
  onUnseen: () => void;
  /** The watcher or the daemon is out of reach, so the state is the last one known. */
  lost: boolean;
  onWall: () => void;
  onStep: (dir: 1 | -1) => void;
};

const KEYS: [string, string][] = [
  ["j / k", "Next / previous action"],
  ["n / Shift+N", "Next / previous failure"],
  ["c", "Before & after, or its video"],
  ["r", "Replay the action in place"],
  ["s", "Storyboard"],
  ["Esc", "Clear the selection"],
  ["space", "Play / pause"],
  ["← / →", "Frame back / forward (Shift: 15)"],
  ["l", "Go live"],
  ["+ / − / 0", "Zoom the scrubber in / out / fit"],
  ["[ / ]", "Previous / next device"],
  ["g", "All devices"],
];

export function DeviceHeader({ entry, serial, count, index, failures, unseen, onUnseen, lost, onFailure, onWall, onStep }: Props) {
  const keys = useRef<HTMLDetailsElement>(null);
  // "?" opens the list; a click elsewhere closes it.
  useEffect(() => {
    const onKey = (event: KeyboardEvent) => {
      if (event.target instanceof HTMLElement && event.target.closest("input, textarea, select")) return;
      if (event.key === "?" && keys.current) keys.current.open = !keys.current.open;
      else if (event.key === "Escape" && keys.current?.open) keys.current.open = false;
    };
    const onClick = (event: MouseEvent) => {
      if (keys.current?.open && !keys.current.contains(event.target as Node)) keys.current.open = false;
    };
    window.addEventListener("keydown", onKey);
    window.addEventListener("click", onClick);
    return () => {
      window.removeEventListener("keydown", onKey);
      window.removeEventListener("click", onClick);
    };
  }, []);

  const properties = entry?.device?.properties;
  const facts = [serial !== entry?.name ? serial : "", properties?.apiLevel ? `API ${properties.apiLevel}` : "", properties?.emulator ? "Emulator" : ""].filter(Boolean);
  return (
    <header className="device-header">
      <button className="button quiet" onClick={onWall} title="Back to all devices (G)" aria-label="All devices">
        <Icon.ChevronLeft /> <span className="label">All devices</span>
      </button>
      <div className="device-id">
        <h1>{entry?.name ?? serial}</h1>
        <p>
          <span className={`device-state tone-${entry?.state.tone ?? "free"}`}>
            <span className="dot" /> {lost && "Last seen: "}
            {entry?.state.text ?? "Unknown"}
            {entry?.owner && (
              <>
                {" by "}
                <TestLabel label={store.label(entry.owner.clientConnectionId)} />
              </>
            )}
          </span>
          {facts.map((fact) => (
            <span key={fact}>{fact}</span>
          ))}
        </p>
      </div>
      <span className="spacer" />
      {unseen > 0 && (
        <button className="button alarm" onClick={onUnseen} title="Show the oldest failure you have not seen">
          {unseen} new
        </button>
      )}
      {failures > 0 && (
        <span className="stepper alarm" role="group" aria-label="Failures">
          <button className="icon-button" onClick={() => onFailure(-1)} title="Previous failure (Shift+N)" aria-label="Previous failure">
            <Icon.ChevronLeft />
          </button>
          <span>{plural(failures, "failure")}</span>
          <button className="icon-button" onClick={() => onFailure(1)} title="Next failure (N)" aria-label="Next failure">
            <Icon.ChevronRight />
          </button>
        </span>
      )}
      {count > 1 && (
        <span className="stepper" role="group" aria-label="Device">
          <button className="icon-button" onClick={() => onStep(-1)} title="Previous device ([)" aria-label="Previous device">
            <Icon.ChevronLeft />
          </button>
          <span>
            {index + 1} of {count}
          </span>
          <button className="icon-button" onClick={() => onStep(1)} title="Next device (])" aria-label="Next device">
            <Icon.ChevronRight />
          </button>
        </span>
      )}
      <details className="keys" ref={keys}>
        <summary className="icon-button" title="Keyboard shortcuts (?)" aria-label="Keyboard shortcuts">
          <Icon.Keyboard />
        </summary>
        <dl>
          {KEYS.map(([key, what]) => (
            <div key={key}>
              <dt>
                {key.split(" / ").map((part, i) => (
                  <span key={part}>
                    {i > 0 && " / "}
                    <kbd>{part}</kbd>
                  </span>
                ))}
              </dt>
              <dd>{what}</dd>
            </div>
          ))}
        </dl>
      </details>
    </header>
  );
}
