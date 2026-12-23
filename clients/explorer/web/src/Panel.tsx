import { action, times } from "./describe";
import type { AppMap, MapArrow, MapScreen } from "./gen/app_map_pb";
import { wayTo } from "./graph";
import { Picture } from "./MapView";

/** Everything the map knows about one screen or one window opened from it. */
export function Panel({ map, screen, onSelect }: { map: AppMap; screen: MapScreen; onSelect: (screenId: string) => void }) {
  const byId = new Map(map.screens.map((other) => [other.id, other]));
  const visits = screen.looks.reduce((sum, look) => sum + look.visits, 0);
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
        Seen {times(visits)}
        {over && <> · opened from <button type="button" className="link" onClick={() => onSelect(over.id)}>{over.name}</button></>}
      </p>

      <h3>{screen.looks.length === 1 ? "What it looks like" : `${screen.looks.length} looks`}</h3>
      <ul className="looks">
        {screen.looks.map((look) => (
          <li key={look.look}>
            <Picture id={look.evidenceId} />
            <span>{times(look.visits)}</span>
          </li>
        ))}
      </ul>

      {inside.length > 0 && (
        <>
          <h3>Opens inside it</h3>
          <ul className="looks looks-small">
            {inside.map((other) => (
              <li key={other.id}>
                <button type="button" onClick={() => onSelect(other.id)}>
                  <Picture id={other.looks[0]?.evidenceId} />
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
