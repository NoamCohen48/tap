import { useEffect, useMemo, useRef } from "react";
import { dateTime, duration } from "@parts/format";
import type { TestDevice, TestRecord } from "@gen/test_pb";
import { AccessContext } from "../access";
import * as Icon from "../icons";
import { outcomeMark, WORDS } from "../logic";
import { RunView } from "../RunView";
import { accessTo, runOf } from "./record";

const nameOf = (record: TestRecord) => record.test?.displayName || record.test?.id || "Test";

export const headline = (record: TestRecord) => `${WORDS[outcomeMark(record.outcome)]}: ${nameOf(record)}`;

const deviceName = ({ serial, manufacturer, model, apiLevel }: TestDevice) =>
  model ? `${model.toLowerCase().startsWith(manufacturer.toLowerCase()) ? "" : `${manufacturer} `}${model} (API ${apiLevel})` : serial;

/** A saved run: the same view as in `tap-test ui`, on nothing but this file. */
export function FilePage({ record }: { record: TestRecord }) {
  const run = useMemo(() => runOf(record), [record]);
  const access = useMemo(() => accessTo(record), [record]);
  const own = record.sources[0];
  const mark = outcomeMark(record.outcome);
  return (
    <AccessContext value={access}>
      <RunView
        title={
          <header className="title">
            <Icon.Mark mark={mark} />
            <h1 title={record.test?.id}>{nameOf(record)}</h1>
            <p>
              {WORDS[mark]} in {duration(Number(record.durationMs) / 1000)}, {dateTime(record.startedAtEpochMs)}
              {record.devices.length > 0 && ` on ${record.devices.map(deviceName).join(", ")}`}
            </p>
            <span className="spacer" />
            <About record={record} />
          </header>
        }
        run={run}
        place={{ file: own?.file ?? "", line: own?.firstLine ?? 0 }}
        apps={[]}
        screenless="No screens were kept during this test."
      />
    </AccessContext>
  );
}

function About({ record }: { record: TestRecord }) {
  const panel = useRef<HTMLDetailsElement>(null);
  // It lies over the tabs, so it closes as any menu does.
  useEffect(() => {
    const close = (event: Event) => {
      if (!panel.current?.open) return;
      const inside = event.target instanceof Node && panel.current.contains(event.target);
      if (event instanceof KeyboardEvent ? event.key === "Escape" : !inside) panel.current.open = false;
    };
    document.addEventListener("pointerdown", close);
    document.addEventListener("keydown", close);
    return () => {
      document.removeEventListener("pointerdown", close);
      document.removeEventListener("keydown", close);
    };
  }, []);
  return (
    <details className="about" ref={panel}>
      <summary>Can show passwords</summary>
      <div>
        <p>
          <strong>Look through it before you share it.</strong> The pictures show the screens as they were, passwords and personal data included. The code, the log and the typed text can hold them too.
        </p>
        {record.omitted.length > 0 && (
          <>
            <p>Not in this file:</p>
            <ul>
              {record.omitted.map((each) => (
                <li key={each}>{each}</li>
              ))}
            </ul>
          </>
        )}
        <dl className="facts">
          {(
            [
              ["Test", record.test?.id],
              ["Devices", record.devices.map((device) => (device.model ? `${deviceName(device)}, ${device.serial}` : device.serial)).join("; ")],
              ["Saved", dateTime(record.savedAtEpochMs)],
              ["Tap", record.tapVersion],
            ] as const
          )
            .filter(([, value]) => value)
            .map(([name, value]) => (
              <div key={name}>
                <dt>{name}</dt>
                <dd>{value}</dd>
              </div>
            ))}
        </dl>
        <p>Everything is in this one file. It loads nothing and sends nothing.</p>
      </div>
    </details>
  );
}
