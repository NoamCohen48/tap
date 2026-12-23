import { clone, equals } from "@bufbuild/protobuf";
import { useCallback, useEffect, useId, useLayoutEffect, useRef, useState } from "react";
import type { StudioClient } from "./api";
import { useCount } from "./count";
import { describeSelector } from "./describe";
import { DIRECTIONS } from "./controls";
import { countLine, needsOne, nodeFor, stepMovement, stepOrigin, stepSelector, stepText, takesSecret, withMovement, withScrollTarget, withSelector, withText, type Movement } from "./edit";
import type { ScreenNode } from "./gen/device_pb";
import { SelectorSchema, type Selector } from "./gen/selector_pb";
import { SelectorOrigin, StepSchema, type Step } from "./gen/studio_pb";
import { candidateChips } from "./nodes";
import { parseSelector } from "./parse";
import type { Target } from "./steps";
import { budgetFields, ExecutionControls, stepBudgets, validBudgets, withBudgets } from "./ExecutionControls";
import { PressFields, ReachBelowField, stepPress, stepReachBelow, validPress, withPress, withReachBelow } from "./PressControls";
import { StabilitySignal } from "./gen/command_pb";
import { StepValues } from "./ValueFields";

type StepEditorProps = {
  step: Step;
  nodes: readonly ScreenNode[];
  client: StudioClient;
  busy: boolean;
  /** The recording's parameters, by name, that the text can come from. */
  parameters?: readonly string[];
  /** Resolves whether it was saved; a refused save keeps the draft. */
  onSave: (step: Step, secretValue?: string) => Promise<boolean>;
  /** Whether there are edits that are not saved; false when the editor closes. */
  onDirty?: (dirty: boolean) => void;
};

/** Edits one recorded step: its selector (another candidate of its node, or typed), what a scroll
 *  until scrolls to, how a swipe, scroll or scroll until moves, the text it enters or checks (or a
 *  secret), and its note. Saving does not run it. */
export function StepEditor(props: StepEditorProps) {
  const { step, onDirty } = props;
  const [dirty, setDirty] = useState(false);
  const [shown, setShown] = useState({ step, draft: 0 });
  // The step changed here (Undo, Redo, another tab). A draft with no edits of its own starts again
  // from it. One with edits is kept, and so is the one just saved, which this change came from.
  if (!sameDefinition(shown.step, step)) setShown({ step, draft: dirty ? shown.draft : shown.draft + 1 });
  const report = useCallback(
    (value: boolean) => {
      setDirty(value);
      onDirty?.(value);
    },
    [onDirty],
  );
  return <Draft key={shown.draft} {...props} onDirty={report} />;
}

/** Whether two states of a step do the same thing, whatever its last run said. */
function sameDefinition(a: Step, b: Step): boolean {
  const [x, y] = [clone(StepSchema, a), clone(StepSchema, b)];
  x.outcome = y.outcome = undefined;
  return equals(StepSchema, x, y);
}

function Draft({
  step,
  nodes,
  client,
  busy,
  parameters = [],
  onSave,
  onDirty,
}: StepEditorProps) {
  const id = useId();
  // The draft of the values `StepValues` edits. It follows the recording (a new outcome, a save)
  // until something is typed here.
  const [values, setValues] = useState(() => clone(StepSchema, step));
  const typing = useRef(false);
  useEffect(() => {
    if (!typing.current) setValues(clone(StepSchema, step));
  }, [step]);
  const changeValues = () => {
    typing.current = true;
    setValues((draft) => clone(StepSchema, draft));
  };
  const original = stepSelector(step);
  const node = nodeFor(nodes, original);
  const [target, setTarget] = useState<Target | null>(original ? { selector: original, origin: stepOrigin(step) } : null);
  const [typed, setTyped] = useState(original ? describeSelector(original) : "");
  const [typedError, setTypedError] = useState<string | null>(null);
  const count = useCount(client, target?.selector);
  const counted =
    count.state === "done" && target ? countLine(count.count, target.selector, needsOne(step)) : null;

  const originalTarget = step.kind.case === "scrollUntil" ? step.kind.value.target : undefined;
  const [scrollTo, setScrollTo] = useState(originalTarget ? describeSelector(originalTarget) : "");
  const parsedScrollTo = originalTarget ? parseSelector(scrollTo) : null;

  const initialMovement = stepMovement(step);
  const [movement, setMovement] = useState<Movement | null>(initialMovement);
  const move = (change: Partial<Movement>) => setMovement((m) => (m ? { ...m, ...change } : m));
  const movementError =
    movement && !(Number.isInteger(movement.distance) && movement.distance >= 1 && movement.distance <= 100)
      ? "The distance is 1 to 100 percent."
      : movement?.maxScrolls !== undefined && !(Number.isInteger(movement.maxScrolls) && movement.maxScrolls >= 0 && movement.maxScrolls <= 1000)
        ? "Max scrolls is 0 to 1000."
        : null;

  // A wait's or an assertion's value goes with its condition (`StepValues`).
  const initialText = step.kind.case === "wait" || step.kind.case === "assertion" ? null : stepText(step);
  const [text, setText] = useState(initialText && "text" in initialText ? initialText.text : "");
  const [secret, setSecret] = useState<string | null>(initialText && "secret" in initialText ? initialText.secret : null);
  const [secretValue, setSecretValue] = useState("");
  const [parameter, setParameter] = useState<string | null>(initialText && "parameter" in initialText ? initialText.parameter : null);
  const [note, setNote] = useState(step.note ?? "");
  const [budgets, setBudgets] = useState(() => stepBudgets(step));
  const [press, setPress] = useState(() => stepPress(step));
  const [reachBelow, setReachBelow] = useState(() => stepReachBelow(step));
  const originalStability = step.kind.case === "appWait" && step.kind.value.command?.op.case === "waitScreenStable" ? step.kind.value.command.op.value : undefined;
  const [quiet, setQuiet] = useState(Number(originalStability?.stableForMs ?? 500n));
  const [stabilityPackage, setStabilityPackage] = useState(originalStability?.packageName ?? "");
  const [signal, setSignal] = useState(originalStability?.signal ?? StabilitySignal.STABILITY_ALL);

  const originOf = (selector: Selector): SelectorOrigin => {
    const index = node?.candidates.findIndex((c) => c.selector && equals(SelectorSchema, c.selector, selector)) ?? -1;
    if (index === 0) return SelectorOrigin.SYNTHESIZED;
    if (index > 0) return SelectorOrigin.ALTERNATIVE;
    return original && equals(SelectorSchema, original, selector) ? stepOrigin(step) : SelectorOrigin.EDITED;
  };

  const type = (value: string) => {
    setTyped(value);
    const parsed = parseSelector(value);
    if ("error" in parsed) {
      setTypedError(`${parsed.error} (at ${parsed.at + 1})`);
      return;
    }
    setTypedError(null);
    setTarget({ selector: parsed.selector, origin: originOf(parsed.selector) });
  };

  const choose = (selector: Selector) => {
    setTarget({ selector, origin: originOf(selector) });
    setTyped(describeSelector(selector));
    setTypedError(null);
  };

  let edited = clone(StepSchema, values);
  edited.outcome = step.outcome;
  if (target && original && !(equals(SelectorSchema, target.selector, original) && target.origin === stepOrigin(step))) {
    edited = withSelector(edited, target);
  }
  if (parsedScrollTo && "selector" in parsedScrollTo && originalTarget && !equals(SelectorSchema, parsedScrollTo.selector, originalTarget)) {
    edited = withScrollTarget(edited, parsedScrollTo.selector);
  }
  const moved =
    movement &&
    initialMovement &&
    (movement.direction !== initialMovement.direction || movement.distance !== initialMovement.distance || movement.maxScrolls !== initialMovement.maxScrolls);
  if (moved) edited = withMovement(edited, movement);
  if (initialText) edited = withText(edited, parameter !== null ? { parameter } : secret !== null ? { secret: secret.trim() } : { text });
  if ((edited.note ?? "") !== note) {
    edited = clone(StepSchema, edited);
    edited.note = note || undefined;
  }
  if (validBudgets(budgets)) edited = withBudgets(edited, budgets);
  if (press && validPress(press)) edited = withPress(edited, press);
  if (reachBelow !== null) edited = withReachBelow(edited, reachBelow);
  const stabilityOk = !originalStability || (Number.isInteger(quiet) && quiet >= 1 && quiet <= 30000);
  if (originalStability && stabilityOk && edited.kind.case === "appWait" && edited.kind.value.command?.op.case === "waitScreenStable") {
    edited = clone(StepSchema, edited);
    if (edited.kind.case === "appWait" && edited.kind.value.command?.op.case === "waitScreenStable") Object.assign(edited.kind.value.command.op.value, { packageName: stabilityPackage, stableForMs: BigInt(quiet), signal });
  }
  const changed = !equals(StepSchema, edited, step) || (secret !== null && secretValue !== "");
  // In the commit, not after it: a click right after an edit must already see it as unsaved.
  useLayoutEffect(() => {
    onDirty?.(changed);
  }, [onDirty, changed]);
  useLayoutEffect(() => () => onDirty?.(false), [onDirty]);
  const scrollToError = parsedScrollTo && "error" in parsedScrollTo ? `${parsedScrollTo.error} (at ${parsedScrollTo.at + 1})` : null;
  const valid = !typedError && !scrollToError && !movementError && validBudgets(budgets) && (!press || validPress(press)) && stabilityOk && (secret === null || secret.trim() !== "");

  const movementFields = movement && (
    <>
      <div className={movement.maxScrolls !== undefined ? "row three" : "row"}>
        <label className="field">
          <span>Direction</span>
          <select value={movement.direction} onChange={(e) => move({ direction: Number(e.target.value) })}>
            {DIRECTIONS.map((d) => (
              <option key={d.to} value={d.direction}>
                {d.name[0]!.toUpperCase() + d.name.slice(1)}
              </option>
            ))}
          </select>
        </label>
        <label className="field">
          <span>Distance (%)</span>
          <input
            type="number"
            min={1}
            max={100}
            value={Number.isNaN(movement.distance) ? "" : movement.distance}
            aria-invalid={movementError?.startsWith("The distance") ?? false}
            onChange={(e) => move({ distance: e.target.valueAsNumber })}
          />
        </label>
        {movement.maxScrolls !== undefined && (
          <label className="field">
            <span>Max scrolls</span>
            <input
              type="number"
              min={0}
              max={1000}
              value={Number.isNaN(movement.maxScrolls) ? "" : movement.maxScrolls}
              aria-invalid={movementError?.startsWith("Max") ?? false}
              onChange={(e) => move({ maxScrolls: e.target.valueAsNumber })}
            />
          </label>
        )}
      </div>
      {movementError && <div className="count-line warn">{movementError}</div>}
    </>
  );

  return (
    <form
      className="step-editor"
      aria-label="Edit the step"
      onSubmit={(e) => {
        e.preventDefault();
        if (changed && valid) {
          void onSave(edited, secret !== null && secretValue !== "" ? secretValue : undefined).then((saved) => {
            if (saved) typing.current = false;
          });
        }
      }}
    >
      {target && (
        <fieldset>
          <legend>Selector</legend>
          {node && node.candidates.length > 1 && (
            <ul className="cands choose" aria-label="Candidates for this element">
              {node.candidates.map((candidate, i) => {
                const selector = candidate.selector!;
                const checked = equals(SelectorSchema, selector, target.selector);
                return (
                  <li key={i} className={`cand${checked ? " first" : ""}`}>
                    <label>
                      <input type="radio" name={`${id}-candidate`} checked={checked} onChange={() => choose(selector)} />
                      <code>{describeSelector(selector)}</code>
                    </label>
                    <span className="chips">
                      {candidateChips(candidate).map((chip) => (
                        <span key={chip.text} className={`chip ${chip.tone}`} title={chip.title}>
                          {chip.text}
                        </span>
                      ))}
                    </span>
                  </li>
                );
              })}
            </ul>
          )}
          <label className="field">
            <span>{node ? "Or type one" : "Selector (Kotlin DSL)"}</span>
            <input
              className="mono"
              value={typed}
              spellCheck={false}
              aria-invalid={!!typedError}
              aria-describedby={`${id}-count`}
              onChange={(e) => type(e.target.value)}
            />
          </label>
          <div id={`${id}-count`} className={`count-line${typedError || counted?.warn ? " warn" : ""}`} aria-live="polite">
            {typedError ??
              (count.state === "counting" ? "Counting…" : count.state === "done" ? counted?.text : count.state === "failed" ? count.message : "")}
          </div>
        </fieldset>
      )}

      {originalTarget && (
        <fieldset>
          <legend>Scroll until</legend>
          <label className="field">
            <span>Element to bring into view</span>
            <input
              className="mono"
              value={scrollTo}
              spellCheck={false}
              aria-invalid={!!scrollToError}
              onChange={(e) => setScrollTo(e.target.value)}
            />
          </label>
          {scrollToError && <div className="count-line warn">{scrollToError}</div>}
          {movementFields}
        </fieldset>
      )}

      {movement && step.kind.case !== "scrollUntil" && (
        <fieldset>
          <legend>Gesture</legend>
          {movementFields}
        </fieldset>
      )}

      <ExecutionControls fields={budgetFields(step)} values={budgets} onChange={setBudgets} />
      {press && <fieldset><legend>Press parameters</legend><PressFields value={press} onChange={setPress} /></fieldset>}
      {reachBelow !== null && <fieldset><legend>Outside the panel</legend><ReachBelowField checked={reachBelow} onChange={setReachBelow} /></fieldset>}
      {originalStability && <fieldset><legend>Screen stability</legend>
        <label className="field"><span>Stability package (empty = whole screen)</span><input value={stabilityPackage} onChange={(e) => setStabilityPackage(e.target.value)} /></label>
        <label className="field"><span>Quiet period (ms)</span><input type="number" min={1} max={30000} value={Number.isNaN(quiet) ? "" : quiet} onChange={(e) => setQuiet(e.target.valueAsNumber)} aria-invalid={!stabilityOk} /></label>
        <label className="field"><span>Stability signal</span><select value={signal} onChange={(e) => setSignal(Number(e.target.value))}><option value={StabilitySignal.STABILITY_ALL}>Tree and pixels</option><option value={StabilitySignal.STABILITY_TREE}>Tree</option><option value={StabilitySignal.STABILITY_PIXELS}>Pixels</option></select></label>
        {!stabilityOk && <p role="alert">Quiet period must be 1..30000 whole milliseconds.</p>}
      </fieldset>}

      <StepValues step={values} parameters={parameters} onChange={changeValues} />

      {initialText && (
        <fieldset>
          <legend>Text</legend>
          {(parameters.length > 0 || parameter !== null) && (
            <label className="field">
              <span>From a parameter</span>
              <select
                value={parameter ?? ""}
                onChange={(e) => {
                  setParameter(e.target.value || null);
                  if (e.target.value) setSecret(null);
                }}
              >
                <option value="">No: the text below</option>
                {[...new Set([...parameters, ...(parameter !== null ? [parameter] : [])])].map((name) => (
                  <option key={name} value={name}>
                    {name}
                  </option>
                ))}
              </select>
            </label>
          )}
          {parameter !== null ? null : secret === null ? (
            <label className="field">
              <span className="sr-only">Text</span>
              <input value={text} onChange={(e) => setText(e.target.value)} />
            </label>
          ) : (
            <div className="row">
              <label className="field">
                <span>Secret name</span>
                <input className="mono" value={secret} onChange={(e) => setSecret(e.target.value)} aria-invalid={!valid} />
              </label>
              <label className="field">
                <span>Value (kept in memory only)</span>
                <input
                  type="password"
                  value={secretValue}
                  autoComplete="off"
                  placeholder="unchanged"
                  onChange={(e) => setSecretValue(e.target.value)}
                />
              </label>
            </div>
          )}
          {takesSecret(step) && parameter === null && (
            <label className="check">
              <input
                type="checkbox"
                checked={secret !== null}
                onChange={(e) => {
                  if (e.target.checked) {
                    setSecret("secret");
                    setSecretValue(text);
                  } else {
                    setSecret(null);
                  }
                }}
              />
              Secret: the recording keeps only its name
            </label>
          )}
        </fieldset>
      )}

      <label className="field">
        <span>Note</span>
        <input value={note} placeholder="Why this step is here" onChange={(e) => setNote(e.target.value)} />
      </label>

      <div className="actions">
        <button type="submit" className="btn primary small" disabled={!changed || !valid || busy}>
          Save
        </button>
        {changed && (
          <button
            type="button"
            className="btn small"
            onClick={() => {
              typing.current = false;
              setValues(clone(StepSchema, step));
              if (original) choose(original);
              setTarget(original ? { selector: original, origin: stepOrigin(step) } : null);
              setText(initialText && "text" in initialText ? initialText.text : "");
              setSecret(initialText && "secret" in initialText ? initialText.secret : null);
              setSecretValue("");
              setParameter(initialText && "parameter" in initialText ? initialText.parameter : null);
              setNote(step.note ?? "");
              setScrollTo(originalTarget ? describeSelector(originalTarget) : "");
              setMovement(initialMovement);
              setBudgets(stepBudgets(step));
              setPress(stepPress(step));
              setReachBelow(stepReachBelow(step));
              setQuiet(Number(originalStability?.stableForMs ?? 500n));
              setStabilityPackage(originalStability?.packageName ?? "");
              setSignal(originalStability?.signal ?? StabilitySignal.STABILITY_ALL);
            }}
          >
            Undo changes
          </button>
        )}
        <span className="hint">Saving does not run the step; replay it to check.</span>
      </div>
    </form>
  );
}
