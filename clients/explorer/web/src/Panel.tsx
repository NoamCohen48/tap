import { useState } from "react";
import type { Change } from "./App";
import { Difference } from "./CompareBar";
import { action, after, amount, shows, times, whyNot } from "./describe";
import { thinned } from "./filter";
import type { AppMap, MapArrow, MapLook, MapScreen, MapState, ScreenChange } from "./gen/app_map_pb";
import { wayTo } from "./graph";
import { Picture } from "./MapView";
import { touches } from "./touches";

type Pictures = (evidenceId?: string) => string | undefined;

/** Everything the map knows about one screen or one window opened from it. `onEdit` = the map is a
 *  saved one, which can be corrected; `change` = what a comparison found on it. */
export function Panel(props: { map: AppMap; screen: MapScreen; crawled: boolean; picture: Pictures; change?: ScreenChange; onSelect: (screenId: string) => void; onEdit?: (change: Change) => Promise<boolean> }) {
  const { map, screen, picture, onSelect, onEdit } = props;
  /** The look or the state in the large picture. */
  const [chosen, setChosen] = useState("");
  const state = screen.states.find((one) => one.id === chosen);
  const shown = screen.looks.find((look) => look.look === chosen) ?? screen.looks[0];
  const byId = new Map(map.screens.map((other) => [other.id, other]));
  const names = new Map(map.screens.map((other) => [other.id, other.name]));
  const whatLed = (one: MapState) => one.causes.map((cause) => `After ${after(cause, screen.id, names)}, ${times(cause.passages.length)}`).join("\n");
  const visits = map.lanes.reduce((sum, lane) => sum + lane.visits.filter((visit) => visit.screenId === screen.id).length, 0);
  const inside = map.screens.filter((other) => other.overScreenId === screen.id);
  const over = byId.get(screen.overScreenId);
  const way = wayTo(map, screen.id);
  const next = map.arrows.filter((arrow) => arrow.fromScreenId === screen.id).sort((a, b) => b.passages.length - a.passages.length);
  return (
    <aside className="panel" aria-label={screen.name}>
      <header>
        <h2>{screen.name}</h2>
        <button type="button" className="quiet" onClick={() => onSelect("")} aria-label="Close">✕</button>
      </header>
      <p className="note">
        {visits ? `Seen ${thinned(map) ? "at least " : ""}${times(visits)}` : "Not seen here"}
        {props.crawled && ", only by the crawler"}
        {over && <> · opened from <button type="button" className="link" onClick={() => onSelect(over.id)}>{over.name}</button></>}
      </p>

      {props.change && <Difference change={props.change} picture={picture} states={screen.states} whatLed={whatLed} />}
      {state && (
        <figure className="look">
          <div><Picture src={picture(state.evidenceId)} /></div>
          <figcaption className="note">{shows(state)}</figcaption>
        </figure>
      )}
      {!state && shown && <Look map={map} look={shown} picture={picture} />}
      {screen.looks.length > 1 && (
        <>
          <h3>{screen.looks.length} looks</h3>
          <ul className="looks looks-small">
            {screen.looks.map((look) => (
              <li key={look.look}>
                <button type="button" aria-pressed={!state && look === shown} onClick={() => setChosen(look.look)}>
                  <Picture src={picture(look.evidenceId)} />
                  <span>{times(look.visits)}</span>
                </button>
              </li>
            ))}
          </ul>
        </>
      )}
      {screen.states.length > 0 && (
        <>
          <h3>What it showed after an action</h3>
          <ul className="states">
            {screen.states.map((one) => (
              <li key={one.id}>
                <button type="button" className={one.hidden ? "state-hidden" : ""} aria-pressed={one === state} onClick={() => setChosen(one === state ? "" : one.id)}>
                  <Picture src={picture(one.evidenceId)} />
                  <span>
                    <strong>{shows(one)}</strong>
                    <small>{whatLed(one)}</small>
                  </span>
                </button>
              </li>
            ))}
          </ul>
        </>
      )}
      {onEdit && <Corrections key={`${screen.name}/${state?.id}`} map={map} screen={screen} shown={state ? undefined : shown} state={state} onEdit={onEdit} />}

      {inside.length > 0 && (
        <>
          <h3>Opens inside it</h3>
          <ul className="looks looks-small">
            {inside.map((other) => (
              <li key={other.id}>
                <button type="button" onClick={() => onSelect(other.id)}>
                  <Picture src={picture(other.looks[0]?.evidenceId)} />
                  <span title={other.name}>{other.name}</span>
                </button>
              </li>
            ))}
          </ul>
        </>
      )}

      <h3>How to get here</h3>
      {way ? (
        <ol className="way">
          {way.map((arrow, index) => (
            <li key={index}>
              {action(arrow.action)}
              {arrow.toScreenId !== screen.id && <span> to {byId.get(arrow.toScreenId)?.name}</span>}
            </li>
          ))}
        </ol>
      ) : (
        <p className="note">No way from the launch of the app was seen.</p>
      )}

      <h3>Goes to</h3>
      {next.length === 0 && screen.exits.length === 0 && <p className="note">Nothing was seen to open from here.</p>}
      <ul className="next">
        {next.map((arrow, index) => (
          <li key={index}>
            <button type="button" onClick={() => onSelect(arrow.toScreenId)}>
              <span>{action(arrow.action)}</span>
              <strong>{byId.get(arrow.toScreenId)?.name}</strong>
              <small>{passages(arrow)}</small>
            </button>
          </li>
        ))}
        {screen.exits.map((exit) => (
          <li key={exit.packageName}>
            <div>
              <span>Leaves the app for</span>
              <strong>{exit.packageName}</strong>
              <small>{times(exit.times)}</small>
            </div>
          </li>
        ))}
      </ul>

      {screen.unopened.length > 0 && (
        <>
          <h3>The crawler did not open</h3>
          <ul className="next">
            {screen.unopened.map((one, index) => (
              <li key={index}>
                <div>
                  <strong>{one.control}</strong>
                  <small>{whyNot(one)}</small>
                </div>
              </li>
            ))}
          </ul>
        </>
      )}
    </aside>
  );
}

function passages(arrow: MapArrow): string {
  const uncertain = arrow.passages.filter((passage) => passage.uncertain).length;
  return [
    times(arrow.passages.length),
    arrow.throughPackage && `through ${arrow.throughPackage}`,
    uncertain && (uncertain === arrow.passages.length ? "uncertain" : `${uncertain} uncertain`),
  ].filter(Boolean).join(", ");
}

/** One look, large, with a dot on every place it was touched. */
function Look({ map, look, picture }: { map: AppMap; look: MapLook; picture: Pictures }) {
  const touched = touches(map, look.look);
  const most = touched.places[0]?.times ?? 1;
  return (
    <figure className="look">
      <div>
        <Picture src={picture(look.evidenceId)} />
        {touched.total > 0 && (
          <svg viewBox={`0 0 ${touched.width} ${touched.height}`} preserveAspectRatio="none" aria-hidden="true">
            {touched.places.map((place, index) => (
              <circle key={index} cx={place.x} cy={place.y} r={touched.width * (0.03 + 0.035 * Math.sqrt(place.times / most))}>
                <title>{`${place.what}: ${times(place.times)}`}</title>
              </circle>
            ))}
          </svg>
        )}
      </div>
      <figcaption className="note">
        {touched.total > 0 ? `Touched ${times(touched.total)} in ${amount(touched.places.length, "place")}` : "Never touched"}
      </figcaption>
    </figure>
  );
}

/** What a person can say about a screen of a saved map. It also holds for sessions added later. */
function Corrections({ map, screen, shown, state, onEdit }: { map: AppMap; screen: MapScreen; shown?: MapLook; state?: MapState; onEdit: (change: Change) => Promise<boolean> }) {
  const [name, setName] = useState(screen.name);
  const [same, setSame] = useState("");
  const [sameState, setSameState] = useState("");
  const others = map.screens.filter((other) => other.id !== screen.id).sort((a, b) => a.name.localeCompare(b.name, undefined, { numeric: true }));
  return (
    <details className="correct">
      <summary>Correct the map</summary>
      <form
        onSubmit={(event) => {
          event.preventDefault();
          void onEdit({ case: "rename", value: { screenId: screen.id, name: name.trim() } });
        }}
      >
        <label>
          <span>Name</span>
          <input required maxLength={80} value={name} onChange={(event) => setName(event.target.value)} />
        </label>
        <button type="submit" disabled={!name.trim() || name.trim() === screen.name}>Rename</button>
      </form>
      {others.length > 0 && (
        <form
          onSubmit={(event) => {
            event.preventDefault();
            void onEdit({ case: "merge", value: { screenIds: [screen.id, same] } });
          }}
        >
          <label>
            <span>Same screen as</span>
            <select value={same} onChange={(event) => setSame(event.target.value)}>
              <option value="">Choose…</option>
              {others.map((other) => <option key={other.id} value={other.id}>{other.name}</option>)}
            </select>
          </label>
          <button type="submit" disabled={!same}>Merge</button>
        </form>
      )}
      {state && screen.states.length > 1 && (
        <form
          onSubmit={(event) => {
            event.preventDefault();
            void onEdit({ case: "mergeStates", value: { stateIds: [state.id, sameState] } });
          }}
        >
          <label>
            <span>What is shown is the same as</span>
            <select value={sameState} onChange={(event) => setSameState(event.target.value)}>
              <option value="">Choose…</option>
              {screen.states.filter((other) => other !== state).map((other) => <option key={other.id} value={other.id}>{shows(other)}</option>)}
            </select>
          </label>
          <button type="submit" disabled={!sameState}>Merge</button>
        </form>
      )}
      <div>
        {state && !state.hidden && <button type="button" onClick={() => void onEdit({ case: "hideState", value: { stateId: state.id } })}>Hide what is shown</button>}
        {screen.looks.length > 1 && shown && (
          <button type="button" onClick={() => void onEdit({ case: "separate", value: { screenId: screen.id, evidenceId: shown.evidenceId } })}>
            Separate the look shown
          </button>
        )}
        {!screen.hidden && <button type="button" onClick={() => void onEdit({ case: "hide", value: { screenId: screen.id } })}>Hide this screen</button>}
      </div>
    </details>
  );
}
