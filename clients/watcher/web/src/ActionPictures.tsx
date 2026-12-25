// Before and after one action, large and side by side, with where it touched; and the storyboard,
// every action's pair in order. Both show the pictures the back end keeps, so they work long after
// the video of that moment is gone.

import { memo, useEffect, useLayoutEffect, useMemo, useRef, useState, type CSSProperties } from "react";
import type { Action } from "./activity";
import { clock, duration, plural } from "@parts/format";
import type { ActionPictures, ScreenPicture } from "./gen/watcher_pb";
import { store, useNow } from "./hooks";
import * as Icon from "./icons";
import { mayArrive, pictureTaken, pictureUrl, screenChanged, storyActions } from "./pictures";
import { onListKey, reveal } from "./scroll";
import { runs } from "./steps";
import { TestLabel } from "./TestLabel";

const PORTRAIT = 9 / 19.5;

/** The device-shaped frame a screen sits in, sized to its box by its aspect ratio. */
export const ratioStyle = (width?: number, height?: number) => ({ "--ratio": width && height ? width / height : PORTRAIT }) as CSSProperties;

/** What the action aimed at: the element's box, and each point it touched. */
function Aim({ action, picture }: { action: Action; picture: ScreenPicture }) {
  const { width, height } = picture;
  const taps = action.event.videoTaps.filter((tap) => tap.xFraction >= 0 && tap.xFraction <= 1 && tap.yFraction >= 0 && tap.yFraction <= 1 && tap.displayWidth > tap.displayHeight === width > height);
  if (!taps.length && !picture.targets.length) return null;
  const radius = Math.min(width, height) * 0.045;
  return (
    <svg className="aim" viewBox={`0 0 ${width} ${height}`} role="img" aria-label="Where the action touched">
      {picture.targets.map((box, index) => (
        <rect key={index} x={box.left * width} y={box.top * height} width={(box.right - box.left) * width} height={(box.bottom - box.top) * height} vectorEffect="non-scaling-stroke" />
      ))}
      {taps.map((tap, index) => (
        <g key={index}>
          <circle className="halo" cx={tap.xFraction * width} cy={tap.yFraction * height} r={radius} />
          <circle cx={tap.xFraction * width} cy={tap.yFraction * height} r={radius} />
        </g>
      ))}
    </svg>
  );
}

function Side({ side, picture, other, action, waiting, gone, onGone }: { side: "before" | "after"; action: Action; picture?: ScreenPicture; other?: ScreenPicture; waiting: boolean; gone: boolean; onGone: (id: string) => void }) {
  const name = side === "before" ? "Before" : "After";
  if (!picture && !waiting) {
    return (
      <div className="pair-missing">
        <strong>No {side} picture</strong>
        <p>{gone ? "It is no longer kept." : `The watcher had no screen from ${side} this action.`}</p>
      </div>
    );
  }
  const shape = picture ?? other;
  return (
    <figure className="pair-side">
      <div className="screen-box">
        <div className={`phone${picture ? "" : " waiting"}`} style={ratioStyle(shape?.width, shape?.height)}>
          {picture ? (
            <>
              <img src={pictureUrl(picture)} width={picture.width} height={picture.height} alt={`The screen ${side} the action`} onError={() => onGone(picture.id)} />
              {side === "before" && <Aim action={action} picture={picture} />}
            </>
          ) : (
            <p>Waiting for the screen to settle</p>
          )}
        </div>
      </div>
      <figcaption>
        <strong>{name}</strong>
        {picture && <span>{pictureTaken(picture, side)}</span>}
      </figcaption>
    </figure>
  );
}

type HeadProps = {
  action: Action;
  pictures?: ActionPictures;
  /** What a performance capture read during the action, when one ran. */
  measured: string;
  /** Plays the action's video in place; undefined when it is no longer kept. */
  onReplay?: () => void;
  replaying: boolean;
  onStopReplay: () => void;
  onCopy: () => void;
  onStep: (dir: 1 | -1) => void;
};

/** Over the pictures: the action, how it went, and for a failed one the whole error. */
export function ActionHead({ action, pictures, measured, onReplay, replaying, onStopReplay, onCopy, onStep }: HeadProps) {
  const { described } = action;
  return (
    <header className="pair-head">
      <button className="icon-button" onClick={() => onStep(-1)} aria-label="Previous action" title="Previous action (k)">
        <Icon.ChevronLeft />
      </button>
      <div className="pair-title">
        <h3 title={action.summary}>
          {described.verb} {described.target && <span className="target">{described.target}</span>}
          {described.input && <span className="row-input">{described.input}</span>}
        </h3>
        <p>
          {action.failed ? <span className="outcome">{described.outcome}</span> : <span>Succeeded</span>}
          <span>{clock(action.event.atEpochMs)}</span>
          <span>took {duration(Number(action.event.durationMs) / 1000)}</span>
          {screenChanged(pictures) === false && <span>no change on screen</span>}
          {measured && <span title="What the test's performance capture read between the action's call and its reply">{measured}</span>}
        </p>
      </div>
      {action.failed && (
        <button className="button" onClick={onCopy} title="Copy the error, why and the log lines around it as text" aria-label="Copy failure">
          <Icon.Copy /> <span className="label">Copy failure</span>
        </button>
      )}
      {replaying ? (
        <button className="button" onClick={onStopReplay} title="Back to the pictures (R)" aria-label="Stop the replay">
          <Icon.Stop /> <span className="label">Stop</span>
        </button>
      ) : (
        <button className="button" disabled={!onReplay} onClick={onReplay} title={onReplay ? "Play the video of this action here (R)" : "The video of this action is not kept"} aria-label="Replay">
          <Icon.Play /> <span className="label">Replay</span>
        </button>
      )}
      <button className="icon-button" onClick={() => onStep(1)} aria-label="Next action" title="Next action (j)">
        <Icon.ChevronRight />
      </button>
      {action.failed && described.detail && (
        <p className="pair-error" title={described.detail}>
          {described.detail}
        </p>
      )}
    </header>
  );
}

/** One action's pair. */
export function BeforeAfter({ action, pictures }: { action?: Action; pictures: ReadonlyMap<string, ActionPictures> }) {
  const now = useNow(1000);
  // The bytes of an old picture may have left the storage while the page still lists it.
  const [gone, setGone] = useState<ReadonlySet<string>>(new Set());
  if (!action) {
    return (
      <div className="view-empty">
        <Icon.Compare />
        <h3>Pick an action</h3>
        <p>
          Choose one in the list, or press <kbd>j</kbd> for the next. Its screen before and after shows here.
        </p>
      </div>
    );
  }
  const found = pictures.get(action.key);
  const waiting = mayArrive(action, now);
  const kept = (picture?: ScreenPicture) => (picture && !gone.has(picture.id) ? picture : undefined);
  const before = kept(found?.before);
  const after = kept(found?.after);
  const onGone = (id: string) => setGone((current) => new Set(current).add(id));
  if (!before && !after && !waiting) {
    return (
      <div className="view-empty">
        <Icon.Compare />
        <h3>No pictures of this action</h3>
        <p>The watcher takes them while a page shows this device. A failed command brings its own.</p>
      </div>
    );
  }
  const shape = before ?? after;
  return (
    <div className={`pair${shape && shape.width > shape.height ? " wide" : ""}${!waiting && !before ? " no-before" : ""}${!waiting && !after ? " no-after" : ""}`}>
      <Side side="before" action={action} picture={before} other={after} waiting={waiting} gone={Boolean(found?.before)} onGone={onGone} />
      <Side side="after" action={action} picture={after} other={before} waiting={waiting} gone={Boolean(found?.after)} onGone={onGone} />
    </div>
  );
}

type StoryProps = {
  actions: Action[];
  pictures: ReadonlyMap<string, ActionPictures>;
  /** Bumped when [pictures] changed in place. */
  version: number;
  selected?: Action;
  onOpen: (key: string) => void;
};

/**
 * Every action's pair, oldest first, one group per test (a connection's run of actions). Tests
 * that passed fold away once a newer one runs, so the current one and the failures stand out.
 */
export function Storyboard({ actions, pictures, version, selected, onOpen }: StoryProps) {
  const [all, setAll] = useState(false);
  // Groups the viewer opened or closed; the rest follow the rule above.
  const [toggled, setToggled] = useState<ReadonlyMap<string, boolean>>(new Map());
  const list = useRef<HTMLDivElement>(null);
  const following = useRef(true);
  // eslint-disable-next-line react-hooks/exhaustive-deps
  const pictured = useMemo(() => storyActions(actions, pictures, true), [actions, pictures, version]);
  const shown = useMemo(() => (all ? pictured : storyActions(pictured, pictures, false)), [all, pictured, pictures]);
  const groups = useMemo(() => {
    const cards = new Set(shown);
    return runs(actions)
      .map((run) => ({ ...run, cards: run.actions.filter((action) => cards.has(action)) }))
      .filter((run) => run.cards.length);
  }, [actions, shown]);

  // Opens on the selected action, else on the newest, and then follows it.
  useLayoutEffect(() => {
    if (selected) reveal(list.current, list.current?.querySelector(".card[aria-current]"), "center");
    // Once, on opening.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);
  useEffect(() => {
    const element = list.current;
    if (element && following.current && !selected) element.scrollTop = element.scrollHeight;
  }, [shown, selected]);

  if (!pictured.length) {
    return (
      <div className="view-empty">
        <Icon.Story />
        <h3>No pictures yet</h3>
        <p>While this page is open, the watcher keeps the screen before and after every action. They line up here as the test runs.</p>
      </div>
    );
  }
  const isOpen = (group: (typeof groups)[number]) => toggled.get(group.key) ?? (group === groups.at(-1) || group.failures > 0 || Boolean(selected && group.cards.includes(selected)));
  const visible = groups.filter(isOpen).flatMap((group) => group.cards);
  // The one card Tab reaches; the arrow keys move from there.
  const stop = selected && visible.includes(selected) ? selected : visible.at(-1);
  return (
    <div className="story-view">
      <p className="story-bar">
        <span>{all ? `All ${pictured.length} actions with pictures` : `${shown.length} of ${pictured.length} actions changed the screen or failed`}</span>
        <button className="link" aria-pressed={all} onClick={() => setAll((on) => !on)}>
          {all ? "Hide the ones that changed nothing" : "Show all"}
        </button>
      </p>
      <div
        ref={list}
        className="story"
        onKeyDown={(event) => onListKey(event, ".card", true)}
        onScroll={(event) => {
          const element = event.currentTarget;
          following.current = element.scrollHeight - element.scrollTop - element.clientHeight < 40;
        }}
      >
        {groups.map((group) => {
          const open = isOpen(group);
          return (
            <section key={group.key}>
              <h4>
                <button aria-expanded={open} onClick={() => setToggled((current) => new Map(current).set(group.key, !open))}>
                  <Icon.ChevronRight />
                  <TestLabel label={store.label(group.connectionId)} />
                  <span className="story-count">
                    {plural(group.actions.length, "action")}
                    {group.failures ? <b className="bad">{plural(group.failures, "failed action")}</b> : ", no failures"}
                  </span>
                  <time>{clock(group.actions[0].event.atEpochMs)}</time>
                </button>
              </h4>
              {open && (
                <ol>
                  {group.cards.map((action) => {
                    const found = pictures.get(action.key);
                    return <StoryCard key={action.key} action={action} before={found?.before} after={found?.after} current={action === selected} stop={action === stop} onOpen={onOpen} />;
                  })}
                </ol>
              )}
            </section>
          );
        })}
      </div>
    </div>
  );
}

type CardProps = { action: Action; before?: ScreenPicture; after?: ScreenPicture; current: boolean; stop: boolean; onOpen: (key: string) => void };

const StoryCard = memo(function StoryCard({ action, before, after, current, stop, onOpen }: CardProps) {
  const { described } = action;
  return (
    <li>
      <button className={`card${action.failed ? " failed" : ""}`} tabIndex={stop ? 0 : -1} aria-current={current || undefined} aria-label={`${action.summary}, ${clock(action.event.atEpochMs)}`} onClick={() => onOpen(action.key)}>
        <span className="card-pair">
          <Thumb picture={before} action={action} aim />
          <Icon.ChevronRight />
          <Thumb picture={after} action={action} />
        </span>
        <span className="card-verb">{described.verb}</span>
        <span className="card-target">{described.target || described.input || "\u00a0"}</span>
        <span className="card-meta">
          {action.failed && <span className="outcome">{described.outcome}</span>}
          <span>{clock(action.event.atEpochMs)}</span>
        </span>
      </button>
    </li>
  );
});

function Thumb({ picture, action, aim }: { picture?: ScreenPicture; action: Action; aim?: boolean }) {
  return (
    <span className={`thumb${picture ? "" : " blank"}`} style={ratioStyle(picture?.width, picture?.height)}>
      {picture && <img src={pictureUrl(picture)} width={picture.width} height={picture.height} alt="" loading="lazy" decoding="async" />}
      {picture && aim && <Aim action={action} picture={picture} />}
    </span>
  );
}
