import { Fragment, type ReactNode } from "react";
import { KINDS, learnedOnly, type Sides, summary } from "./compare";
import { shows } from "./describe";
import { type CompareMapsResponse, type MapControl, type MapState, type ScreenChange, ScreenChangeKind } from "./gen/app_map_pb";
import { Picture } from "./MapView";

export const SIDE_COLORS = new Map([["before", "var(--lane-6)"], ["after", "var(--lane-1)"]]);
const ORDER = [ScreenChangeKind.NEW, ScreenChangeKind.CHANGED, ScreenChangeKind.NOT_REACHED];

/** Chooses the sides and lists the screens that differ. `options` are the options of each select. */
export function CompareBar(props: { sides: Sides; options: ReactNode; result?: CompareMapsResponse; selected: string; onSides: (sides: Sides) => void; onSelect: (screenId: string) => void; onClose: () => void }) {
  const { sides, result, selected } = props;
  const changes = result?.changes ?? [];
  const screens = new Map(result?.map?.screens.map((screen) => [screen.id, screen]));
  return (
    <section className="compare" aria-label="Comparison">
      <div className="bar">
        {(["before", "after"] as const).map((which) => (
          <label key={which} className="choice">
            <i className="swatch" style={{ background: SIDE_COLORS.get(which) }} />
            <span>{which === "before" ? "Before" : "After"}</span>
            <select value={sides[which]} onChange={(event) => props.onSides({ ...sides, [which]: event.target.value })}>{props.options}</select>
          </label>
        ))}
        {result && <strong role="status">{summary(changes)}</strong>}
        <span className="spacer" />
        <button type="button" onClick={props.onClose}>End comparison</button>
      </div>
      {changes.length > 0 && learnedOnly(result!).map((text) => <p key={text} className="compare-note">{text}</p>)}
      {changes.length > 0 && (
        <dl>
          {ORDER.map((kind) => {
            const found = changes.filter((change) => change.kind === kind);
            return found.length > 0 && (
              <Fragment key={kind}>
                <dt>{KINDS[kind]}</dt>
                <dd>
                  {found.map((change) => (
                    <button key={change.screenId} type="button" aria-pressed={change.screenId === selected} onClick={() => props.onSelect(change.screenId)}>
                      {screens.get(change.screenId)?.name}
                    </button>
                  ))}
                </dd>
              </Fragment>
            );
          })}
        </dl>
      )}
    </section>
  );
}

/** What differs on one screen. `states` = those of the screen, `whatLed` = the actions that led to one. */
export function Difference({ change, picture, states, whatLed }: { change: ScreenChange; picture: (evidenceId?: string) => string | undefined; states: MapState[]; whatLed: (state: MapState) => ReactNode }) {
  if (change.kind === ScreenChangeKind.NEW) return <p className="difference">New: only the after side came here.</p>;
  if (change.kind === ScreenChangeKind.NOT_REACHED) return <p className="difference">The after side did not come here. The app can still have this screen.</p>;
  return (
    <div className="difference">
      <ul className="looks">
        <li><Picture src={picture(change.beforeEvidenceId)} /><span>Before</span></li>
        <li><Picture src={picture(change.afterEvidenceId)} /><span>After</span></li>
      </ul>
      <Controls title="Added" controls={change.added} />
      <Controls title="Removed" controls={change.removed} />
      <States title="Only the after side showed" ids={change.newStateIds} {...{ states, whatLed }} />
      <States title="Not seen after" ids={change.notSeenStateIds} {...{ states, whatLed }} />
      {change.added.length + change.removed.length + change.newStateIds.length + change.notSeenStateIds.length === 0 && <p>Its layout changed, but nothing that can be pressed or typed in came or went.</p>}
    </div>
  );
}

/** Both sides took the action, and only one showed this after it. */
function States({ title, ids, states, whatLed }: { title: string; ids: string[]; states: MapState[]; whatLed: (state: MapState) => ReactNode }) {
  const found = states.filter((state) => ids.includes(state.id));
  if (!found.length) return null;
  return (
    <>
      <h3>{title}</h3>
      <ul className="controls">
        {found.map((state) => (
          <li key={state.id}>
            <strong>{shows(state)}</strong>
            <small>{whatLed(state)}</small>
          </li>
        ))}
      </ul>
    </>
  );
}

function Controls({ title, controls }: { title: string; controls: MapControl[] }) {
  if (!controls.length) return null;
  return (
    <>
      <h3>{title}</h3>
      <ul className="controls">
        {controls.map((one, index) => (
          <li key={index}>
            <strong>{one.text || one.resourceName}</strong>
            {one.text && one.resourceName && <small>{one.resourceName}</small>}
          </li>
        ))}
      </ul>
    </>
  );
}
