import { useRef, useEffect, useState } from "react";
import { createPortal } from "react-dom";
import type { StudioClient } from "./api";
import { describeStep, describeWait, stepKind } from "./describe";
import { stepChips } from "./edit";
import { errorMessage } from "./frames";
import type { ScreenNode } from "./gen/device_pb";
import type { Outcome, Parameter, Session, Step } from "./gen/studio_pb";
import { ChoiceDialog, useModal } from "./Dialogs";
import { Close, Down, Download, Play, Stop, Trash, Up, Upload } from "./icons";
import { describeNumbers, passed, type Measured, type ReplayRequest, type StepState } from "./replay";
import { Library } from "./Library";
import { Parameters } from "./Parameters";
import { Runs } from "./Runs";
import { StepEditor } from "./StepEditor";

export type LastRun = { tone: "fail" | "info" | "ok"; text: string } | null;

const KIND_LABELS = { app: "app", action: "action", key: "key", system: "system", device: "device", type: "type", assertion: "assert", wait: "wait" } as const;

export function StepsPanel({
  client,
  steps,
  missingSecrets,
  recording,
  lastRun,
  selectedId,
  insertAfterId,
  states,
  measured,
  measurable,
  measuring,
  onMeasuring,
  replaying,
  busy,
  nodes,
  onSelect,
  onNewRecording,
  onReplay,
  onStop,
  onOpen,
  onUpdate,
  onDelete,
  onMove,
  onDuplicate,
  session,
  onSession,
  parameters,
  onParameters,
  onDirty,
  canUndo,
  canRedo,
  onUndo,
  onRedo,
}: {
  client: StudioClient;
  steps: readonly Step[];
  missingSecrets: readonly string[];
  recording: boolean;
  lastRun: LastRun;
  /** The selected step: new steps are added after it. */
  selectedId: string | null;
  /** The step new ones go after; the selected one unless steps were added while it was edited. */
  insertAfterId: string | null;
  /** How each step went in the replay that runs or ran last. */
  states: Record<string, StepState>;
  /** How the app performed in the last replay, when it was measured. */
  measured: Measured | null;
  /** The package a measured replay measures; empty when no app is known. */
  measurable: string;
  measuring: boolean;
  onMeasuring: (measuring: boolean) => void;
  replaying: boolean;
  busy: boolean;
  /** The newest frame's nodes, to offer the other candidates of a step's element. */
  nodes: readonly ScreenNode[];
  onSelect: (stepId: string | null) => void;
  onNewRecording: () => void;
  onReplay: (request: ReplayRequest) => void;
  onStop: () => void;
  onOpen: (document: string) => void;
  onUpdate: (step: Step, secretValue?: string) => Promise<boolean>;
  onDelete: (stepId: string) => void;
  onMove: (stepId: string, beforeStepId: string) => void;
  onDuplicate: (stepId: string) => void;
  session: Session;
  onSession: (session: Session) => void;
  parameters: readonly Parameter[];
  onParameters: (parameters: Parameter[]) => Promise<boolean>;
  /** Whether the open step has edits that are not saved. */
  onDirty: (dirty: boolean) => void;
  canUndo: boolean;
  canRedo: boolean;
  onUndo: () => void;
  onRedo: () => void;
}) {
  const [exporting, setExporting] = useState(false);
  // Replacing recorded steps asks first, in the page's own dialog (not a blocking `confirm`).
  const [replacing, setReplacing] = useState<{ kind: "new" } | { kind: "open"; name: string; document: string } | null>(null);
  const list = useRef<HTMLOListElement>(null);
  const file = useRef<HTMLInputElement>(null);
  const locked = replaying || busy;

  useEffect(() => {
    const target = selectedId ? list.current?.querySelector(`[data-step="${CSS.escape(selectedId)}"]`) : list.current?.lastElementChild;
    target?.scrollIntoView?.({ block: "nearest" });
  }, [steps.length, selectedId]);

  const open = async (chosen: File | undefined) => {
    if (!chosen) return;
    const document = await chosen.text();
    if (steps.length) setReplacing({ kind: "open", name: chosen.name, document });
    else onOpen(document);
  };

  const insertIndex = steps.findIndex((s) => s.id === insertAfterId);

  return (
    <section className="panel steps-col" aria-label="Steps">
      <div className="panel-h">
        <h2>Steps</h2>
        <span className="count">{plural(steps.length, "step")}</span>
        <span className="spacer" />
        {replaying ? (
          <button type="button" className="btn small" onClick={onStop}>
            <Stop />
            Stop
          </button>
        ) : (
          <button
            type="button"
            className="btn small"
            disabled={steps.length === 0 || busy}
            title="Run every step from the first"
            onClick={() => onReplay({})}
          >
            <Play />
            Replay
          </button>
        )}
        <button type="button" className="btn small" disabled={!canUndo || locked} title="Undo (Ctrl+Z). The recording only: what ran on the device stays done." onClick={onUndo}>
          Undo
        </button>
        <button type="button" className="btn small" disabled={!canRedo || locked} title="Redo (Ctrl+Shift+Z)" onClick={onRedo}>
          Redo
        </button>
        <button
          type="button"
          className="btn small"
          disabled={locked}
          title="Open a Tap recording file"
          onClick={() => file.current?.click()}
        >
          <Upload />
          Open
        </button>
        <input
          ref={file}
          type="file"
          accept=".json,application/json"
          hidden
          aria-label="Recording file"
          onChange={(e) => {
            void open(e.target.files?.[0]);
            e.target.value = "";
          }}
        />
        <button
          type="button"
          className="btn small"
          disabled={steps.length === 0 || locked}
          onClick={() => setReplacing({ kind: "new" })}
        >
          New
        </button>
        <button type="button" className="btn small primary" disabled={steps.length === 0} onClick={() => setExporting(true)}>
          <Download />
          Export
        </button>
      </div>
      {!recording && <div className="paused-note">Recording paused: steps run on the device but are not added.</div>}
      {lastRun && (
        <div className={`last-run ${lastRun.tone}`} role={lastRun.tone === "fail" ? "alert" : "status"}>
          {lastRun.text}
        </div>
      )}
      {measured && (
        <div className="measured" role="status">
          {measured.total && (
            <>
              <code>{measured.packageName}</code> {describeNumbers(measured.total)}
            </>
          )}
          {measured.problem && <div className="measured-problem">{measured.total ? measured.problem : `Not measured: ${measured.problem}`}</div>}
        </div>
      )}
      {measurable && (
        <label className="measure" title="Samples the app's frames, CPU and memory during Replay, Run and Run from here, and shows them per step">
          <input type="checkbox" checked={measuring} disabled={locked} onChange={(e) => onMeasuring(e.target.checked)} />
          <span>
            Measure <code>{measurable}</code> during a replay
          </span>
        </label>
      )}
      <div className="steps-sections">
        <Library client={client} session={session} busy={locked} onSession={onSession} />
        <Parameters parameters={parameters} busy={locked} onSave={onParameters} />
        <Runs client={client} revision={session.recordingRevision} busy={locked} />
      </div>
      <ol className="steps" ref={list}>
        {steps.length === 0 ? (
          <li className="empty">Select an element on the screen, then act on it, assert or wait. Or open a recording.</li>
        ) : (
          steps.map((step, i) => {
            const kind = stepKind(step) ?? "action";
            const wait = describeWait(step);
            const selected = step.id === selectedId;
            const chips = stepChips(step, missingSecrets);
            return (
              <li
                key={step.id}
                data-step={step.id}
                className={`step${selected ? " sel" : ""}${!selectedId && i === steps.length - 1 ? " new" : ""}`}
              >
                <span className="num">{i + 1}</span>
                <button type="button" className="step-main" aria-expanded={selected} onClick={() => onSelect(selected ? null : step.id)}>
                  <span className={`kind k-${kind}`}>{KIND_LABELS[kind]}</span>
                  <code>{describeStep(step)}</code>
                  {wait && (
                    <span className="wait">
                      after <code>{wait}</code>
                    </span>
                  )}
                  {step.note && <span className="note">{step.note}</span>}
                  {chips.length > 0 && (
                    <span className="chips">
                      {chips.map((chip) => (
                        <span key={chip.text} className={`chip ${chip.tone}`} title={chip.title}>
                          {chip.text}
                        </span>
                      ))}
                    </span>
                  )}
                  {step.outcome && measured?.steps[step.id] && <span className="numbers">{describeNumbers(measured.steps[step.id]!)}</span>}
                </button>
                <Result state={states[step.id]} outcome={step.outcome} />
                {selected && (
                  <div className="step-open">
                    <div className="step-tools" role="group" aria-label={`Step ${i + 1}`}>
                      <button
                        type="button"
                        className="btn small"
                        disabled={locked}
                        onClick={() => onReplay({ fromStepId: step.id, only: true })}
                      >
                        <Play />
                        Run
                      </button>
                      <button type="button" className="btn small" disabled={locked} onClick={() => onReplay({ fromStepId: step.id })}>
                        Run from here
                      </button>
                      <span className="spacer" />
                      <button
                        type="button"
                        className="iconbtn"
                        aria-label="Move up"
                        title="Move up"
                        disabled={locked || i === 0}
                        onClick={() => onMove(step.id, steps[i - 1]!.id)}
                      >
                        <Up />
                      </button>
                      <button
                        type="button"
                        className="iconbtn"
                        aria-label="Move down"
                        title="Move down"
                        disabled={locked || i === steps.length - 1}
                        onClick={() => onMove(step.id, steps[i + 2]?.id ?? "")}
                      >
                        <Down />
                      </button>
                      <button type="button" className="btn small" disabled={locked} onClick={() => onDuplicate(step.id)}>
                        Duplicate
                      </button>
                      <button
                        type="button"
                        className="iconbtn"
                        aria-label="Delete the step"
                        title="Delete"
                        disabled={locked}
                        onClick={() => onDelete(step.id)}
                      >
                        <Trash />
                      </button>
                    </div>
                    <StepEditor key={step.id} step={step} nodes={nodes} client={client} busy={locked} parameters={parameters.map((p) => p.name)} onSave={onUpdate} onDirty={onDirty} />
                  </div>
                )}
              </li>
            );
          })
        )}
      </ol>
      <div className="hint-line">
        {insertIndex >= 0 ? (
          <>
            New steps go after step {insertIndex + 1}.{" "}
            <button type="button" className="linkbtn" onClick={() => onSelect(null)}>
              Add at the end
            </button>
          </>
        ) : (
          "Each action is recorded after the wait that proves it can run: its element was on screen and matched once."
        )}
      </div>
      {replacing && (
        <ChoiceDialog
          title={replacing.kind === "new" ? "Start a new recording?" : `Open ${replacing.name}?`}
          body={
            <p>
              {replacing.kind === "new"
                ? `The ${plural(steps.length, "recorded step")} will be discarded. Export them first to keep them.`
                : `It replaces the ${plural(steps.length, "recorded step")}. Export them first to keep them.`}
            </p>
          }
          choices={[
            {
              label: replacing.kind === "new" ? "Discard and start new" : "Replace",
              primary: true,
              onChoose: () => {
                setReplacing(null);
                if (replacing.kind === "new") onNewRecording();
                else onOpen(replacing.document);
              },
            },
          ]}
          onCancel={() => setReplacing(null)}
        />
      )}
      {exporting && <ExportDrawer client={client} onClose={() => setExporting(false)} />}
    </section>
  );
}

function Result({ state, outcome }: { state: StepState | undefined; outcome: Outcome | undefined }) {
  if (state === "run") return <span className="res run">running…</span>;
  if (!outcome)
    return (
      <span className="res none" title="Not run since it was edited or opened">
        —
      </span>
    );
  if (passed(outcome)) return <span className="res">✓ {outcome.durationMs} ms</span>;
  const why = outcome.mismatch || outcome.error?.message || (outcome.failure ? "the call failed" : "failed");
  return (
    <span className="res fail" title={why}>
      ✗ failed
    </span>
  );
}

const plural = (count: number, noun: string) => `${count} ${noun}${count === 1 ? "" : "s"}`;

export function ExportDrawer({ client, onClose }: { client: StudioClient; onClose: () => void }) {
  const [state, setState] = useState<{ document: string; name: string; format: string } | { error: string } | null>(null);
  const [language, setLanguage] = useState<"json" | "pytest">("json");
  const [python, setPython] = useState<{ source: string } | { error: string } | null>(null);
  const [copied, setCopied] = useState(false);
  const box = useRef<HTMLDivElement>(null);
  useModal(box, onClose, 'button[aria-label="Close"]');

  useEffect(() => {
    let cancelled = false;
    client.getRecording({}).then(
      (r) => !cancelled && setState({ document: r.document, format: r.recording?.format ?? "", name: fileName(firstApp(r.recording?.steps ?? []) ?? "recording") }),
      (e: unknown) => !cancelled && setState({ error: errorMessage(e) }),
    );
    return () => {
      cancelled = true;
    };
  }, [client]);

  useEffect(() => {
    if (language !== "pytest" || python) return;
    let cancelled = false;
    client.exportPytest({}).then(
      (r) => !cancelled && setPython({ source: r.source }),
      (e: unknown) => !cancelled && setPython({ error: errorMessage(e) }),
    );
    return () => {
      cancelled = true;
    };
  }, [client, language, python]);

  const download = (document: string, name: string, contentType = "application/json") => {
    const url = URL.createObjectURL(new Blob([document], { type: contentType }));
    const a = window.document.createElement("a");
    a.href = url;
    a.download = name;
    // In the document (Firefox ignores a detached link), and the URL outlives the click: the
    // browser fetches it after `click()` returns, so revoking it at once cancels the download.
    window.document.body.append(a);
    a.click();
    a.remove();
    setTimeout(() => URL.revokeObjectURL(url), 60_000);
  };

  return createPortal(
    <div className="drawer-back" onClick={(e) => e.target === e.currentTarget && onClose()}>
      <div className="drawer" role="dialog" aria-modal="true" aria-labelledby="export-title" ref={box}>
        <div className="panel-h">
          <h2 id="export-title">Export recording</h2>
          <span className="count">{language === "pytest" ? "pytest" : state && "format" in state ? state.format : ""}</span>
          <span className="seg" role="group" aria-label="Export as">
            <button type="button" aria-pressed={language === "json"} onClick={() => setLanguage("json")}>
              Recording
            </button>
            <button type="button" aria-pressed={language === "pytest"} onClick={() => setLanguage("pytest")}>
              pytest
            </button>
          </span>
          <span className="spacer" />
          <button type="button" className="iconbtn" aria-label="Close" onClick={onClose}>
            <Close />
          </button>
        </div>
        {language === "pytest" ? (
          python === null ? (
            <div className="empty">Loading…</div>
          ) : "error" in python ? (
            <div className="panel-b">
              <div className="error" role="alert">
                {python.error}
              </div>
            </div>
          ) : (
            <pre data-testid="recording-python">{python.source}</pre>
          )
        ) : state === null ? (
          <div className="empty">Loading…</div>
        ) : "error" in state ? (
          <div className="panel-b">
            <div className="error">{state.error}</div>
          </div>
        ) : (
          <pre data-testid="recording-json">{state.document}</pre>
        )}
        <div className="foot">
          <small>
            {language === "pytest" ? (
              <>
                Uses <code>tap-e2e</code>'s public API and retries nothing. It needs <code>tap start</code> first, and secrets come from the environment.
              </>
            ) : (
              <>
                Commands are <code>tap.v1</code> messages in proto3 JSON: replay one by sending it unchanged. Secret values are not in the file,
                only their names.
              </>
            )}
          </small>
          {language === "pytest" && python && "source" in python && (
            <button type="button" className="btn primary" onClick={() => download(python.source, "test_recording.py", "text/x-python")}>
              <Download />
              Download
            </button>
          )}
          {language === "json" && state && "document" in state && (
            <>
              <button
                type="button"
                className="btn"
                onClick={() =>
                  navigator.clipboard?.writeText(state.document).then(
                    () => setCopied(true),
                    () => setCopied(false),
                  )
                }
              >
                {copied ? "Copied" : "Copy JSON"}
              </button>
              <button type="button" className="btn primary" onClick={() => download(state.document, state.name)}>
                <Download />
                Download
              </button>
            </>
          )}
        </div>
      </div>
    </div>,
    document.body,
  );
}

/** The package of the recording's first app step: what the file is named after. */
export function firstApp(steps: readonly Step[]): string | undefined {
  for (const step of steps) if (step.kind.case === "app") return step.kind.value.packageName;
  return undefined;
}

function fileName(prefix: string): string {
  const stamp = new Date().toISOString().slice(0, 16).replace(/[-:]/g, "").replace("T", "-");
  return `${prefix}-${stamp}.tap-recording.json`;
}
