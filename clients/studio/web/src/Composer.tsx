import { create, equals } from "@bufbuild/protobuf";
import { useId, useMemo, useState, type ReactNode } from "react";
import type { StudioClient } from "./api";
import { AppControls } from "./AppControls";
import { DIRECTIONS, Directions, Group, Row, directionName } from "./controls";
import { useCount, useElementInfo, type ElementInfo } from "./count";
import { DeviceControls } from "./DeviceControls";
import { describeSelector } from "./describe";
import { RangeType, StandardAction, type Direction } from "./gen/command_pb";
import { SelectorCandidateSchema, type ScreenNode } from "./gen/device_pb";
import { SelectorSchema, type Node } from "./gen/selector_pb";
import { Check, Condition, SelectorOrigin, type PerformRequest } from "./gen/studio_pb";
import { isEditable, isScrollable, scrollableAround, shortClass, tapLabel } from "./geometry";
import { Arrow } from "./icons";
import { assertsFor, candidateChips, looksDynamic, waitsFor } from "./nodes";
import { parseCondition, parseSelector } from "./parse";
import type { Intent } from "./ScreenView";
import * as steps from "./steps";
import { onTabListKey } from "./tabs";
import type { Target } from "./steps";
import { TextEntry } from "./TextEntry";
import { OutsidePanelControls, PressControls } from "./PressControls";

/** The composer's tabs: the three kinds of step on the selected element, then the app and the device. */
export type Tab = Intent | "app" | "device";

export const TABS: { tab: Tab; label: string; key: string; title: string }[] = [
  { tab: "act", label: "Act", key: "1", title: "Perform an action on the element" },
  { tab: "assert", label: "Assert", key: "2", title: "Check the element as it is now" },
  { tab: "wait", label: "Wait", key: "3", title: "Wait until something happens to the element" },
  { tab: "app", label: "App", key: "4", title: "Launch, stop or wait for the app" },
  { tab: "device", label: "Device", key: "5", title: "Rotate, set conditions, answer dialogs and notifications" },
];

/** A drag being set up: the element it starts on; the next element picked on the screen is where it drops. */
export type DragFrom = { source: Target; node: ScreenNode; note?: string };

/**
 * A scroll until being set up: the container has been scrolled `scrolls` times towards
 * `direction` (probes, not recorded), and the next element picked on the screen is its target.
 */
export type Seek = {
  container: Target;
  /** The container as when the search started; the screen follows it on newer frames. */
  containerNode: ScreenNode;
  direction: Direction;
  distance: number;
  scrolls: number;
  /** Why the last pick could not be used. */
  note?: string;
};

type Props = {
  client: StudioClient;
  children?: ReactNode;
  tab: Tab;
  onTab: (tab: Tab) => void;
  /** The selected node, as on the newest frame that had it. */
  node: ScreenNode | null;
  /** The newest frame still has it. */
  onScreen: boolean;
  /** The newest frame's nodes, to find the scrollable container of an element. */
  nodes: readonly ScreenNode[];
  onSelect: (node: ScreenNode) => void;
  busy: boolean;
  /** What a step on the node targets: its first candidate, or the one picked here. */
  target: Target | null;
  /** Picks the candidate steps on the node use. */
  onChoose: (node: ScreenNode, index: number) => void;
  onPerform: (request: PerformRequest) => void;
  /** Adds the step without running it: a wait or check for a screen that is not here yet. */
  onAdd: (request: PerformRequest) => void;
  /** How far swipes and scrolls move, in percent of the element. */
  distance: number;
  onDistance: (percent: number) => void;
  /** The scroll until being set up, if any. */
  seek: Seek | null;
  /** Starts a scroll until on the selected (scrollable) element: one probe scroll, then a pick. */
  onSeek: (direction: Direction) => void;
  onSeekAgain: () => void;
  onSeekCancel: () => void;
  /** The drag being set up, if any. */
  drag: DragFrom | null;
  /** Starts a drag from the selected element: the next pick is its destination. */
  onDrag: () => void;
  onDragCancel: () => void;
  /** Bumped after every step run: the Device tab reads the device again. */
  revision: number;
  /** The app under test (the App tab). */
  appPackage: string;
  onAppPackage: (pkg: string) => void;
  /** The packages of the windows on screen, offered as the app. */
  packages: string[];
};

/**
 * Where steps are made: the selected element and its selector, then what to do with it. **Act**
 * performs an action, **Assert** checks the element as it is now, **Wait** waits until something
 * happens to it. **App** is apart from any element: launch, stop or wait for the app. Each runs on
 * the device and, while recording, is added when it passes. The device's own buttons are under
 * the phone.
 */
export function Composer(props: Props) {
  const { tab, node, target } = props;
  const checking = tab === "assert" || tab === "wait";
  // Waits and assertions may be about what is not on the screen, so a selector can be typed.
  const [typed, setTyped] = useState("");
  const [withoutRunning, setWithoutRunning] = useState(false);
  const parsed = useMemo(() => (typed.trim() ? parseSelector(typed) : null), [typed]);
  const authored = useMemo<Target | null>(() => (checking && parsed && "selector" in parsed ? { selector: parsed.selector, origin: SelectorOrigin.EDITED } : null), [checking, parsed]);
  const checkTarget = authored ?? target;
  const count = useCount(props.client, authored?.selector ?? (props.onScreen ? target?.selector : undefined));
  const info = useElementInfo(props.client, props.onScreen && tab === "act" ? target?.selector : undefined);
  const picking = !!props.seek || !!props.drag;
  const live = count.state === "done" ? count.count : null;
  const usable = !!target && props.onScreen && !props.busy;
  const checkUsable = !!checkTarget && !(parsed && "error" in parsed) && !props.busy;
  // What a check offers follows the element on the screen; a typed selector has none.
  const checkNode = !authored && props.onScreen ? node : null;
  const submitCheck = withoutRunning ? props.onAdd : props.onPerform;
  const panel = useId();
  return (
    <section className={`panel composer tone-${tab}`} aria-label="Composer">
      <div className="intents" role="tablist" aria-label="Step kind" onKeyDown={onTabListKey}>
        {TABS.map((i) => (
          <button
            key={i.tab}
            type="button"
            role="tab"
            id={`${panel}-${i.tab}`}
            className={i.tab === "app" ? "apart" : i.tab === "device" ? "apart-next" : undefined}
            aria-selected={tab === i.tab}
            tabIndex={tab === i.tab ? 0 : -1}
            aria-controls={panel}
            aria-keyshortcuts={i.key}
            disabled={picking && tab !== i.tab}
            title={`${i.title} (key ${i.key})`}
            onClick={() => props.onTab(i.tab)}
          >
            {i.label} <kbd aria-hidden="true">{i.key}</kbd>
          </button>
        ))}
      </div>
      <div className="panel-b" role="tabpanel" id={panel} aria-labelledby={`${panel}-${tab}`}>
        {props.children}
        {tab === "app" ? (
          <AppControls appPackage={props.appPackage} onAppPackage={props.onAppPackage} packages={props.packages} busy={props.busy} onPerform={props.onPerform} />
        ) : tab === "device" ? (
          <DeviceControls client={props.client} busy={props.busy} onPerform={props.onPerform} revision={props.revision} />
        ) : props.seek ? (
          <SeekCard seek={props.seek} busy={props.busy} onAgain={props.onSeekAgain} onCancel={props.onSeekCancel} />
        ) : props.drag ? (
          <DragCard drag={props.drag} onCancel={props.onDragCancel} />
        ) : (
          <>
            <Selected node={node} onScreen={props.onScreen} target={target} count={count} onChoose={props.onChoose} />
            {tab === "act" && node && target && (
              <div key={node.ref}>
                <ActOnElement
                    node={node}
                    target={target}
                    usable={usable}
                    container={isScrollable(node) ? null : scrollableAround(props.nodes, node)}
                    pressTarget={pressTarget(props.nodes, node, target)}
                    onSelect={props.onSelect}
                    distance={props.distance}
                    onDistance={props.onDistance}
                    onPerform={props.onPerform}
                    onSeek={props.onSeek}
                    onDrag={props.onDrag}
                  info={info}
                />
              </div>
            )}
            {checking && (
              <div className="crow">
                <label className="rl" htmlFor={`${panel}-typed`}>
                  Selector
                </label>
                <div className="actions">
                  <input
                    id={`${panel}-typed`}
                    className="grow mono"
                    value={typed}
                    spellCheck={false}
                    placeholder={'Or type one, e.g. res("login")'}
                    aria-invalid={!!parsed && "error" in parsed}
                    onChange={(e) => setTyped(e.target.value)}
                  />
                </div>
                <div className={`why${parsed && "error" in parsed ? " bad" : ""}`} aria-live="polite">
                  {parsed && "error" in parsed
                    ? `${parsed.error} (at ${parsed.at + 1})`
                    : authored
                      ? count.state === "done"
                        ? `Matches ${count.count} element${count.count === 1 ? "" : "s"} now. It does not have to be on the screen.`
                        : count.state === "failed"
                          ? count.message
                          : " "
                      : "For an element that is not on the screen, or has gone."}
                </div>
                {checkTarget && (
                  <label className="check">
                    <input type="checkbox" checked={withoutRunning} onChange={(e) => setWithoutRunning(e.target.checked)} />
                    Add to the recording without running it now
                  </label>
                )}
              </div>
            )}
            {checking && checkTarget && (
              <div key={`${tab}-${authored ? "typed" : (node?.ref ?? "none")}`}>
                {tab === "assert" && <AssertOnElement node={checkNode} target={checkTarget} usable={checkUsable} live={live} verb={withoutRunning ? "Add" : "Assert"} onPerform={submitCheck} />}
                {tab === "wait" && <WaitOnElement node={checkNode} target={checkTarget} usable={checkUsable} live={live} verb={withoutRunning ? "Add" : "Wait"} onPerform={submitCheck} />}
              </div>
            )}
            {tab === "assert" && checkTarget && (
              <p className="hint-line">An assertion checks the element as it is now and fails at once. For something that is still on its way, use Wait.</p>
            )}
          </>
        )}
      </div>
    </section>
  );
}

function Selected({
  node,
  onScreen,
  target,
  count,
  onChoose,
}: {
  node: ScreenNode | null;
  onScreen: boolean;
  target: Target | null;
  count: ReturnType<typeof useCount>;
  onChoose: (node: ScreenNode, index: number) => void;
}) {
  const id = useId();
  if (!node) {
    return (
      <div className="selected none">
        <b>No element selected.</b> Click one on the screen (a right-click reaches every element) or pick it in the screen tree.
      </div>
    );
  }
  const candidates = node.candidates.length
    ? node.candidates
    : node.selector
      ? [create(SelectorCandidateSchema, { selector: node.selector })]
      : [];
  const selector = target?.selector;
  return (
    <div className="selected">
      <div className="node-head">
        <span className="cls">{shortClass(node)}</span>
        <span className="ref">@{node.ref}</span>
        {node.text && <span className="label">“{node.text}”</span>}
        {isScrollable(node) && <span className="tag">scrollable</span>}
        {isEditable(node) && <span className="tag">editable</span>}
        {node.web && (
          <span className="tag" title="Part of a web page: Tap cannot tell whether it is checked, nor what covers it inside the page">
            web
          </span>
        )}
        {!onScreen && <span className="tag warn">not on the current screen</span>}
      </div>
      {candidates.length === 0 ? (
        <div className="gapnote">
          <b>No selector finds only this element.</b> It has no resource id, text or content description that tells it apart, so Tap cannot
          act on it. Give it a <code>contentDescription</code> (Views) or a <code>testTag</code> with <code>testTagsAsResourceId</code>{" "}
          (Compose).
        </div>
      ) : (
        <>
          <ul className="cands choose" aria-label="Selector candidates">
            {candidates.map((candidate, i) => {
              const used = !!selector && !!candidate.selector && equals(SelectorSchema, candidate.selector, selector);
              return (
                <li key={i} className={`cand${used ? " first" : ""}`}>
                  <label>
                    <input type="radio" name={`${id}-candidate`} checked={used} onChange={() => onChoose(node, i)} />
                    <code>{describeSelector(candidate.selector)}</code>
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
          <div className="count-line" aria-live="polite">
            {count.state === "done"
              ? `Matches ${count.count} element${count.count === 1 ? "" : "s"} now.`
              : count.state === "failed"
                ? count.message
                : " "}
            {selector && looksDynamic(selector) && " The text has digits, which usually change between runs."}
          </div>
        </>
      )}
    </div>
  );
}

/** A row whose only selector is a synthesized index pick is pressed through its label, which
 *  survives the list scrolling (`tapLabel`); anything else is pressed as itself. */
function pressTarget(nodes: readonly ScreenNode[], node: ScreenNode, target: Target): Target {
  if (target.selector.pick.case !== "at" || target.origin !== SelectorOrigin.SYNTHESIZED) return target;
  const label = tapLabel(nodes, node);
  return label?.selector ? steps.synthesized(label.selector) : target;
}

function ActOnElement({
  node,
  target,
  usable,
  container,
  pressTarget,
  onSelect,
  distance,
  onDistance,
  onPerform,
  onSeek,
  onDrag,
  info,
}: {
  node: ScreenNode;
  target: Target;
  usable: boolean;
  /** The scrollable node holding a node that does not scroll itself. */
  container: ScreenNode | null;
  /** What a tap or long press targets: the element, or the label it is pressed through. */
  pressTarget: Target;
  onSelect: (node: ScreenNode) => void;
  distance: number;
  onDistance: (percent: number) => void;
  onPerform: (r: PerformRequest) => void;
  onSeek: (direction: Direction) => void;
  onDrag: () => void;
  /** What the element offers: its accessibility actions and its range. */
  info: ElementInfo;
}) {
  const id = useId();
  const scrollable = isScrollable(node);
  return (
    <Group title="On the element">
      <Row label="Press">
        <button type="button" className="btn primary" disabled={!usable} onClick={() => onPerform(steps.gesture(pressTarget, "tap"))}>
          Tap
        </button>
        <button type="button" className="btn" disabled={!usable} onClick={() => onPerform(steps.gesture(pressTarget, "doubleTap"))}>
          Double tap
        </button>
        <button type="button" className="btn" disabled={!usable} onClick={() => onPerform(steps.gesture(pressTarget, "longTap"))}>
          Long press
        </button>
        <button type="button" className="btn" disabled={!usable} title="Long-press it, then drop it on the element you click next" onClick={onDrag}>
          Drag to…
        </button>
      </Row>
      <PressControls target={pressTarget} disabled={!usable} onPerform={onPerform} />
      <OutsidePanelControls target={pressTarget} disabled={!usable} onPerform={onPerform} />
      <Row label="Swipe">
        <Directions verb="Swipe" disabled={!usable} onDirection={(d) => onPerform(steps.swipe(target, d, distance))} />
      </Row>
      <Row label="Pinch">
        <button type="button" className="btn" disabled={!usable} title="Two fingers apart from its centre: zoom in" onClick={() => onPerform(steps.pinch(target, true, distance))}>
          Open
        </button>
        <button type="button" className="btn" disabled={!usable} title="Two fingers together towards its centre: zoom out" onClick={() => onPerform(steps.pinch(target, false, distance))}>
          Close
        </button>
      </Row>
      <Row label="Scroll" why={scrollable || container ? undefined : "Not scrollable, and nothing around it scrolls."}>
        {scrollable ? (
          <Directions verb="Scroll" disabled={!usable} onDirection={(d) => onPerform(steps.scroll(target, d, distance))} />
        ) : container ? (
          <>
            <span className="unit">This element does not scroll.</span>
            <button type="button" className="btn" onClick={() => onSelect(container)}>
              Select the {shortClass(container)} around it
            </button>
          </>
        ) : (
          <Directions verb="Scroll" disabled onDirection={() => undefined} />
        )}
      </Row>
      <div className="crow">
        <label className="rl" htmlFor={`${id}-distance`}>
          Distance
        </label>
        <div className="actions distance">
          <input
            id={`${id}-distance`}
            type="range"
            min={10}
            max={100}
            step={5}
            value={distance}
            aria-valuetext={`${distance} percent of the element`}
            onChange={(e) => onDistance(Number(e.target.value))}
          />
          <output htmlFor={`${id}-distance`} className="unit">
            {distance} % of the element
          </output>
          {/* Always laid out (hidden at the default), so the row keeps its height when it shows. */}
          <button
            type="button"
            className={distance === steps.DEFAULT_DISTANCE ? "btn ghost idle" : "btn ghost"}
            onClick={() => onDistance(steps.DEFAULT_DISTANCE)}
          >
            Reset
          </button>
        </div>
        <div className="why">How far the fingers move in a swipe, a scroll or a pinch. Short is gentle; long goes further.</div>
      </div>
      {(scrollable || container) && (
        <Row label="Fling" why={scrollable ? undefined : "Flings the element itself; select the container to fling the list."}>
          <Directions verb="Fling" disabled={!usable} onDirection={(d) => onPerform(steps.fling(target, d))} />
        </Row>
      )}
      {scrollable && (
        <Row label="Scroll until" why="Scrolls once, then you click the element to bring into view, or scroll again.">
          <Directions verb="Find by scrolling" disabled={!usable} onDirection={onSeek} />
        </Row>
      )}
      {isEditable(node) && (
        <Row label="Text">
          <TextEntry
            key={node.ref}
            node={node}
            disabled={!usable}
            onSubmit={(how, input) => onPerform(how.how === "set" ? steps.setText(target, input) : steps.typeText(target, input, how))}
          >
            <button type="button" className="btn" disabled={!usable} onClick={() => onPerform(steps.gesture(target, "clearText"))}>
              Clear
            </button>
            <button
              type="button"
              className="btn"
              disabled={!usable}
              title="imeAction(): the keyboard's action key (Search, Go, Done…) for this field"
              onClick={() => onPerform(steps.gesture(target, "performImeAction"))}
            >
              Submit
            </button>
          </TextEntry>
        </Row>
      )}
      <Offered key={node.ref} info={info} target={target} usable={usable} onPerform={onPerform} />
    </Group>
  );
}

/** The accessibility actions the element offers, by name, as a screen reader would. */
const ACTIONS: Partial<Record<StandardAction, string>> = {
  [StandardAction.A11Y_EXPAND]: "Expand",
  [StandardAction.A11Y_COLLAPSE]: "Collapse",
  [StandardAction.A11Y_DISMISS]: "Dismiss",
  [StandardAction.A11Y_SCROLL_FORWARD]: "Scroll forward",
  [StandardAction.A11Y_SCROLL_BACKWARD]: "Scroll backward",
  [StandardAction.A11Y_SCROLL_UP]: "Scroll up",
  [StandardAction.A11Y_SCROLL_DOWN]: "Scroll down",
  [StandardAction.A11Y_SCROLL_LEFT]: "Scroll left",
  [StandardAction.A11Y_SCROLL_RIGHT]: "Scroll right",
  [StandardAction.A11Y_PAGE_UP]: "Page up",
  [StandardAction.A11Y_PAGE_DOWN]: "Page down",
  [StandardAction.A11Y_PAGE_LEFT]: "Page left",
  [StandardAction.A11Y_PAGE_RIGHT]: "Page right",
  [StandardAction.A11Y_SHOW_ON_SCREEN]: "Show on screen",
  [StandardAction.A11Y_CONTEXT_CLICK]: "Context click",
  [StandardAction.A11Y_PRESS_AND_HOLD]: "Press and hold",
  [StandardAction.A11Y_SELECT]: "Select",
  [StandardAction.A11Y_CLEAR_SELECTION]: "Clear selection",
  [StandardAction.A11Y_FOCUS]: "Focus",
  [StandardAction.A11Y_CLEAR_FOCUS]: "Clear focus",
  [StandardAction.A11Y_COPY]: "Copy",
  [StandardAction.A11Y_CUT]: "Cut",
  [StandardAction.A11Y_PASTE]: "Paste",
};

/** What only accessibility reaches: the element's own actions (custom ones such as "Archive"
 *  first: they stand in for a swipe), and its value when it is a range. */
function Offered({ info, target, usable, onPerform }: { info: ElementInfo; target: Target; usable: boolean; onPerform: (r: PerformRequest) => void }) {
  const id = useId();
  const range = info.state === "done" ? info.range : undefined;
  const [value, setValue] = useState<number | null>(null);
  if (info.state !== "done") return null;
  const standard = info.actions.filter((a) => ACTIONS[a]);
  const shown = value ?? range?.current ?? 0;
  const step = range?.type === RangeType.RANGE_INT ? 1 : range ? (range.max - range.min) / 100 : 1;
  return (
    <>
      {(standard.length > 0 || info.customActions.length > 0) && (
        <Row label="Actions">
          {info.customActions.map((label) => (
            <button key={`c-${label}`} type="button" className="btn" disabled={!usable} title={`performCustomAction("${label}")`} onClick={() => onPerform(steps.accessibilityAction(target, { custom: label }))}>
              {label}
            </button>
          ))}
          {standard.map((a) => (
            <button key={a} type="button" className="btn ghost" disabled={!usable} title={`performAction(${StandardAction[a]!.replace("A11Y_", "")})`} onClick={() => onPerform(steps.accessibilityAction(target, { standard: a }))}>
              {ACTIONS[a]}
            </button>
          ))}
        </Row>
      )}
      {range && range.max > range.min && (
        <div className="crow">
          <label className="rl" htmlFor={`${id}-progress`}>
            Value
          </label>
          <div className="actions distance">
            <input
              id={`${id}-progress`}
              type="range"
              min={range.min}
              max={range.max}
              step={step}
              value={shown}
              onChange={(e) => setValue(Number(e.target.value))}
            />
            <output htmlFor={`${id}-progress`} className="unit">
              {Number(shown.toFixed(2))} of {range.min}–{range.max}
            </output>
            <button type="button" className="btn" disabled={!usable} title="setProgress(): exact, in its own units" onClick={() => onPerform(steps.setProgress(target, Number(shown.toFixed(4))))}>
              Set
            </button>
          </div>
          <div className="why">Now {Number(range.current.toFixed(2))}. Set through accessibility: exact, where a drag lands on a pixel.</div>
        </div>
      )}
    </>
  );
}

/** A drag being set up: where it starts, and what to do next. */
function DragCard({ drag, onCancel }: { drag: DragFrom; onCancel: () => void }) {
  return (
    <section className="seek" aria-label="Drag" aria-live="polite">
      <h3>Drag to…</h3>
      <p>
        From <code>{describeSelector(drag.source.selector)}</code>.
      </p>
      <p className="ask">
        <b>Click the element to drop it on</b> on the screen. It is recorded as one <code>dragTo</code> step.
      </p>
      {drag.note && <p className="why bad">{drag.note}</p>}
      <div className="actions">
        <button type="button" className="btn" onClick={onCancel}>
          Cancel
        </button>
      </div>
      <p className="why">Esc cancels.</p>
    </section>
  );
}

/** The scroll until being set up: what has been scrolled, and what to do next. */
function SeekCard({ seek, busy, onAgain, onCancel }: { seek: Seek; busy: boolean; onAgain: () => void; onCancel: () => void }) {
  const to = DIRECTIONS.find((d) => d.direction === seek.direction)!.to;
  const times = seek.scrolls === 1 ? "once" : `${seek.scrolls} times`;
  return (
    <section className="seek" aria-label="Scroll until" aria-live="polite">
      <h3>Scroll until</h3>
      <p>
        {busy && seek.scrolls === 0 ? "Scrolling " : "Scrolled "}
        <code>{describeSelector(seek.container.selector)}</code> {directionName(seek.direction)}
        {seek.scrolls > 0 && ` ${times}`}.
      </p>
      <p className="ask">
        <b>Click the element you are looking for</b> on the screen, inside the outlined container. It is recorded as one{" "}
        <code>scrollUntil</code> step.
      </p>
      {seek.note && <p className="why bad">{seek.note}</p>}
      <div className="actions">
        <button type="button" className="btn primary" disabled={busy} onClick={onAgain}>
          <Arrow to={to} />
          Scroll again
        </button>
        <button type="button" className="btn" onClick={onCancel}>
          Cancel
        </button>
      </div>
      <p className="why">The scrolls so far ran on the device and are not recorded. Esc cancels.</p>
    </section>
  );
}

/** A text or count to check, and the two ways to check text (equals or contains). */
function ValueChecks({
  node,
  live,
  usable,
  verb,
  tone,
  onText,
  onCount,
}: {
  node: ScreenNode | null;
  live: number | null;
  usable: boolean;
  verb: string;
  tone: "assert" | "wait";
  onText: (text: string, contains: boolean) => void;
  onCount: (count: number) => void;
}) {
  const id = useId();
  const [text, setText] = useState(node?.text ?? "");
  const [contains, setContains] = useState(false);
  const [countText, setCountText] = useState<string | null>(null);
  const shown = countText ?? (live !== null ? String(live) : "");
  const whole = /^\d+$/.test(shown) ? Number(shown) : null;
  const tooMany = tone === "wait" && whole !== null && whole > steps.MAX_WAIT_COUNT;
  const count = tooMany ? null : whole;
  return (
    <>
      <form
        className="crow"
        aria-label={`${verb} text`}
        onSubmit={(e) => {
          e.preventDefault();
          onText(text, contains);
        }}
      >
        <label className="rl" htmlFor={`${id}-text`}>
          Text
        </label>
        <div className="actions">
          <span className="seg" role="group" aria-label="How the text matches">
            <button type="button" aria-pressed={!contains} onClick={() => setContains(false)}>
              equals
            </button>
            <button type="button" aria-pressed={contains} onClick={() => setContains(true)}>
              contains
            </button>
          </span>
          <input id={`${id}-text`} className="grow" value={text} onChange={(e) => setText(e.target.value)} />
          <button
            type="submit"
            className={`btn ${tone}`}
            disabled={!usable || (contains && !text)}
            title={contains && !text ? "Every text contains nothing: enter the text to look for" : undefined}
          >
            {verb}
          </button>
        </div>
      </form>
      <form
        className="crow"
        aria-label={`${verb} count`}
        onSubmit={(e) => {
          e.preventDefault();
          if (count !== null) onCount(count);
        }}
      >
        <label className="rl" htmlFor={`${id}-count`}>
          Count
        </label>
        <div className="actions">
          <input
            id={`${id}-count`}
            className="num"
            inputMode="numeric"
            value={shown}
            aria-invalid={count === null && shown !== ""}
            onChange={(e) => setCountText(e.target.value)}
          />
          <span className="unit">matching elements</span>
          <button
            type="submit"
            className={`btn ${tone}`}
            disabled={!usable || count === null}
            title={tooMany ? `A wait counts up to ${steps.MAX_WAIT_COUNT}` : undefined}
          >
            {verb}
          </button>
        </div>
      </form>
    </>
  );
}

/** A wait until the element satisfies a typed condition: `ElementWait.until`, all parts at once. */
function UntilCondition({ usable, verb, onUntil }: { usable: boolean; verb: string; onUntil: (until: Node) => void }) {
  const id = useId();
  const [typed, setTyped] = useState("");
  const parsed = useMemo(() => (typed.trim() ? parseCondition(typed) : null), [typed]);
  const bad = !!parsed && "error" in parsed;
  return (
    <form
      className="crow"
      aria-label={`${verb} condition`}
      onSubmit={(e) => {
        e.preventDefault();
        if (parsed && "condition" in parsed) onUntil(parsed.condition);
      }}
    >
      <label className="rl" htmlFor={`${id}-until`}>
        Condition
      </label>
      <div className="actions">
        <input
          id={`${id}-until`}
          className="grow mono"
          value={typed}
          spellCheck={false}
          placeholder={'e.g. enabled() and text("Pay")'}
          aria-invalid={bad}
          aria-describedby={`${id}-until-why`}
          onChange={(e) => setTyped(e.target.value)}
        />
        <button type="submit" className="btn wait" disabled={!usable || !parsed || bad}>
          {verb}
        </button>
      </div>
      <div id={`${id}-until-why`} className={`why${bad ? " bad" : ""}`} aria-live="polite">
        {parsed && "error" in parsed ? `${parsed.error} (at ${parsed.at + 1})` : "Every part holds on this element at the same moment."}
      </div>
    </form>
  );
}

function AssertOnElement({
  node,
  target,
  usable,
  live,
  verb,
  onPerform,
}: {
  node: ScreenNode | null;
  target: Target;
  usable: boolean;
  live: number | null;
  verb: string;
  onPerform: (r: PerformRequest) => void;
}) {
  return (
    <Group title="On the element" note="its state now">
      <Row label="State">
        {assertsFor(node).map((option) => (
          <button key={option.label} type="button" className="btn assert" disabled={!usable} onClick={() => onPerform(steps.assertion(target, option.expect))}>
            {option.label}
          </button>
        ))}
      </Row>
      <ValueChecks
        node={node}
        live={live}
        usable={usable}
        verb={verb}
        tone="assert"
        onText={(text, contains) => onPerform(steps.assertion(target, { check: contains ? Check.TEXT_CONTAINS : Check.TEXT_EQUALS, text }))}
        onCount={(count) => onPerform(steps.assertion(target, { check: Check.COUNT, count }))}
      />
    </Group>
  );
}

function WaitOnElement({
  node,
  target,
  usable,
  live,
  verb,
  onPerform,
}: {
  node: ScreenNode | null;
  target: Target;
  usable: boolean;
  live: number | null;
  verb: string;
  onPerform: (r: PerformRequest) => void;
}) {
  return (
    <Group title="Until the element is" note="up to the device's wait timeout">
      <Row label="State">
        {waitsFor(node, target.selector).map((option) => (
          <button
            key={option.label}
            type="button"
            className="btn wait"
            title={option.title}
            disabled={!usable}
            onClick={() => onPerform(steps.wait(target, option.until))}
          >
            {option.label}
          </button>
        ))}
      </Row>
      <ValueChecks
        node={node}
        live={live}
        usable={usable}
        verb={verb}
        tone="wait"
        onText={(text, contains) => onPerform(steps.wait(target, { condition: contains ? Condition.TEXT_CONTAINS : Condition.TEXT_EQUALS, text }))}
        onCount={(count) => onPerform(steps.wait(target, { condition: Condition.COUNT, count }))}
      />
      <UntilCondition usable={usable} verb={verb} onUntil={(until) => onPerform(steps.wait(target, { condition: Condition.UNTIL, until }))} />
    </Group>
  );
}
