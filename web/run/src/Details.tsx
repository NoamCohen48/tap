import { useEffect, useRef, useState, type KeyboardEvent, type ReactNode } from "react";
import { describe, selector as selectorText } from "@parts/describe";
import { clockMs, duration } from "@parts/format";
import { NodeFlag } from "@gen/selector_pb";
import { useAccess } from "./access";
import { useLoaded } from "./hooks";
import * as Icon from "./icons";
import { failedCall, pythonSelector, sourceOf, stepWindow } from "./logic";
import { useScreen } from "./Screens";
import type { Run } from "./run";
import type { Chosen } from "./RunView";

export type Tab = "code" | "call" | "elements" | "log" | "error" | "output";
const TABS: [Tab, string][] = [
  ["code", "Code"],
  ["call", "Call"],
  ["elements", "Elements"],
  ["log", "Log"],
  ["error", "Error"],
  ["output", "Runner output"],
];

type Props = { run?: Run; at: number; place: { file: string; line: number }; apps: string[]; output?: ReactNode; tab: Tab; onTab: (tab: Tab) => void; chosen?: Chosen; onChoose: (chosen: Chosen) => void };

export function Details({ run, at, place, apps, output, tab, onTab, chosen, onChoose }: Props) {
  const tabs = TABS.filter(([key]) => (key !== "error" || run?.failure || run?.failureText) && (key !== "output" || output));
  const open = tabs.some(([key]) => key === tab) ? tab : "code";
  const onKey = (event: KeyboardEvent<HTMLElement>) => {
    const by = event.key === "ArrowRight" ? 1 : event.key === "ArrowLeft" ? -1 : 0;
    if (!by) return;
    const next = tabs[(tabs.findIndex(([key]) => key === open) + by + tabs.length) % tabs.length][0];
    onTab(next);
    document.getElementById(`tab-${next}`)?.focus();
  };
  return (
    <section className="details" aria-label="Details">
      <div role="tablist" className="tabs" onKeyDown={onKey}>
        {tabs.map(([key, label]) => (
          <button key={key} id={`tab-${key}`} role="tab" aria-selected={key === open} aria-controls="panel" tabIndex={key === open ? 0 : -1} onClick={() => onTab(key)}>
            {label}
          </button>
        ))}
      </div>
      <div role="tabpanel" id="panel" className="panel" aria-labelledby={`tab-${open}`}>
        {open === "code" && <Code place={place} run={run} at={at} />}
        {open === "call" && <Call run={run} at={at} />}
        {open === "elements" && <Elements run={run} at={at} chosen={chosen} onChoose={onChoose} />}
        {open === "log" && <Log run={run} at={at} apps={apps} />}
        {open === "error" && <ErrorText run={run} />}
        {open === "output" && output}
      </div>
    </section>
  );
}

/** The line that made the call, in the file as it was when the test ran. */
function Code({ place, run, at }: { place: Props["place"]; run?: Run; at: number }) {
  const step = run?.steps[at];
  const access = useAccess();
  const [frame, setFrame] = useState(0);
  const current = `${run?.id}/${at}`;
  useEffect(() => setFrame(0), [current]);
  // What failed the test, when it was no call to Tap: its line comes after the last step.
  const broke = run?.failure && !failedCall(run) ? run.failure.source : [];
  const failedHere = broke.length > 0 && at === (run?.steps.length ?? 0) - 1;
  const frames = failedHere ? broke : (step?.event.source ?? []);
  const source = failedHere ? broke[frame] : sourceOf(step, frame);
  const file = source?.file ?? place.file;
  const line = source?.line ?? place.line;
  const { value, error } = useLoaded(file && run ? `${run.testId}\n${run.id}\n${file}` : "", (signal) => access.source(file, signal));
  const marked = useRef<HTMLLIElement>(null);
  useEffect(() => {
    // In braces: newer browsers return a promise here, which React would take for a clean-up.
    marked.current?.scrollIntoView({ block: "center" });
  }, [value, line]);
  return (
    <div className="code">
      <div className="frames">
        {frames.length > 1 ? (
          frames.map((each, index) => (
            <button key={index} aria-pressed={index === frame} onClick={() => setFrame(index)} title={`${each.file}:${each.line}`}>
              {each.function || each.file}
            </button>
          ))
        ) : (
          <span>{line ? `${file}:${line}` : file}</span>
        )}
      </div>
      {frames.length > 1 && (
        <p className="note">
          {file}:{line}
        </p>
      )}
      {failedHere && <p className="note">The test failed at this line, after its last step.</p>}
      {value?.changed && <p className="note">This is the code that ran. The file has changed since.</p>}
      {!file && <p className="empty">The runner did not say which file this test is in.</p>}
      {error && <p className="empty">{error}</p>}
      {value?.parts.map((part) => (
        <ol key={part.firstLine} className="lines" style={{ counterReset: `line ${part.firstLine - 1}` }}>
          {part.text.split("\n").map((text, index) => {
            const number = part.firstLine + index;
            const broken = broke.some((each) => each.file === file && each.line === number);
            return (
              <li key={number} ref={number === line ? marked : undefined} className={broken ? "here broke" : number === line ? "here" : undefined}>
                <code>{text || " "}</code>
              </li>
            );
          })}
        </ol>
      ))}
    </div>
  );
}

function Call({ run, at }: { run?: Run; at: number }) {
  const step = run?.steps[at];
  if (!step) return <p className="empty">Choose a step to see its call.</p>;
  const event = step.event;
  const said = describe(event);
  const facts: [string, string][] = [
    ["Call", said.verb],
    ["Target", said.target],
    ["Input", said.input],
    ["Result", event.result ?? ""],
    ["Outcome", step.running ? "running" : said.outcome || "OK"],
    ["Detail", said.detail],
    ["Started", clockMs(event.atEpochMs)],
    ["Took", step.running ? "" : duration(Number(event.durationMs) / 1000)],
    ["Step", event.step ?? ""],
    ["Device", event.serial],
  ];
  return (
    <>
      <Facts facts={facts} />
      {said.why.length > 0 && <pre className="why">{said.why.join("\n")}</pre>}
      {event.indeterminate && <p className="note">The call was cancelled after it was sent, so its effect is not known.</p>}
    </>
  );
}

const Facts = ({ facts }: { facts: [string, string][] }) => (
  <dl className="facts">
    {facts
      .filter(([, value]) => value)
      .map(([name, value]) => (
        <div key={name}>
          <dt>{name}</dt>
          <dd>{value}</dd>
        </div>
      ))}
  </dl>
);

function Elements({ run, at, chosen, onChoose }: { run?: Run; at: number; chosen?: Chosen; onChoose: (chosen: Chosen) => void }) {
  const step = run?.steps[at];
  const screens = [step?.before, step?.after].filter((screen) => screen !== undefined);
  const shown = screens.find((screen) => screen.evidenceId === chosen?.evidenceId) ?? screens[0] ?? run?.latest[0];
  const { value, error } = useScreen(shown?.evidenceId ?? "");
  const current = useRef<HTMLButtonElement>(null);
  const at2 = chosen?.evidenceId === shown?.evidenceId ? (chosen?.node ?? -1) : -1;
  useEffect(() => {
    // In braces: newer browsers return a promise here, which React would take for a clean-up.
    current.current?.scrollIntoView({ block: "nearest" });
  }, [value, at2]);
  if (!shown) return <p className="empty">No screen was kept around this call.</p>;
  if (error) return <p className="empty">{error}</p>;
  if (!value) return null;
  const nodes = value;
  if (!nodes.length) return <p className="empty">The elements of this screen were not kept.</p>;
  const node = nodes[at2];
  return (
    <div className="elements">
      {screens.length > 1 && screens[0].evidenceId !== screens[1].evidenceId && (
        <div className="frames">
          {screens.map((screen, index) => (
            <button key={index} aria-pressed={screen === shown} onClick={() => onChoose({ evidenceId: screen.evidenceId, node: -1 })}>
              {index ? "After" : "Before"}
            </button>
          ))}
        </div>
      )}
      {node ? (
        <div className="element">
          <Selector code={pythonSelector(node.selector)} text={selectorText(node.selector)} byIndex={node.byIndex} />
          <Facts
            facts={[
              ["Text", node.text ?? ""],
              ["Description", node.contentDescription ?? ""],
              ["Hint", node.hint ?? ""],
              ["Resource", node.resourceName ?? ""],
              ["Class", node.className ?? ""],
              ["State", node.flags.map((flag) => NodeFlag[flag].replace("FLAG_", "").toLowerCase().replaceAll("_", " ")).join(", ")],
              ["Package", node.windowPackage],
            ]}
          />
        </div>
      ) : (
        <p className="note">Click an element on the screen, or here, to get its selector.</p>
      )}
      <ul className="tree">
        {nodes.map((each, index) => (
          <li key={index}>
            <button ref={index === at2 ? current : undefined} aria-current={index === at2 || undefined} style={{ paddingLeft: 12 + Math.min(each.depth, 16) * 10 }} onClick={() => onChoose({ evidenceId: shown.evidenceId, node: index })}>
              {(each.className ?? "node").split(".").at(-1)} <b>{each.text || each.contentDescription || each.resourceName?.split("/").at(-1)}</b>
            </button>
          </li>
        ))}
      </ul>
    </div>
  );
}

function Selector({ code, text, byIndex }: { code?: string; text: string; byIndex: boolean }) {
  const [copied, setCopied] = useState("");
  if (!text) return <p className="note">No selector matches only this element.</p>;
  const shown = code ?? text;
  return (
    <>
      <div className="selector">
        <code>{shown}</code>
        {code && (
          <button className="button" onClick={() => navigator.clipboard.writeText(code).then(() => setCopied(code))}>
            {copied === code ? <Icon.Check /> : <Icon.Copy />} {copied === code ? "Copied" : "Copy"}
          </button>
        )}
      </div>
      {byIndex && <p className="note">It counts elements, so it breaks when their order changes.</p>}
    </>
  );
}

function Log({ run, at, apps }: { run?: Run; at: number; apps: string[] }) {
  const access = useAccess();
  const [whole, setWhole] = useState(false);
  const [onlyApps, setOnlyApps] = useState(true);
  const only = onlyApps && apps.length > 0;
  const span = run && !whole ? stepWindow(run, at) : { from: 0n, until: 0n };
  const key = run?.id ? [run.id, run.running, run.running && run.steps.length, span.from, span.until, only].join() : "";
  const { value, error } = useLoaded(key, (signal) => access.log(span, only, signal));
  return (
    <div className="log">
      <div className="frames">
        <button aria-pressed={!whole} onClick={() => setWhole(false)}>
          This step
        </button>
        <button aria-pressed={whole} onClick={() => setWhole(true)}>
          Whole test
        </button>
        {apps.length > 0 && (
          <label>
            <input type="checkbox" checked={onlyApps} onChange={(event) => setOnlyApps(event.target.checked)} /> Only the app
          </label>
        )}
      </div>
      {error && <p className="empty">{error}</p>}
      {value?.issues.map((issue) => (
        <p key={issue} className="note">
          {issue}
        </p>
      ))}
      {value && !value.rows.length && <p className="empty">No log lines here.</p>}
      <ol className="log-rows">
        {value?.rows.map((row, index) => (
          <li key={index} className={`p-${row.priority}`} title={`${row.serial} ${row.packages.join(", ")}`}>
            <span>{clockMs(row.atEpochMs)}</span> <b>{row.priority}</b> <i>{row.tag}</i> {row.message}
          </li>
        ))}
      </ol>
      {value?.cut && <p className="note">There are more lines. These are the first ones.</p>}
    </div>
  );
}

const ErrorText = ({ run }: { run?: Run }) => <pre className="output">{run?.failureText || `${run?.failure?.type}: ${run?.failure?.message}`}</pre>;
