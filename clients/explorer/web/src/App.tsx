import type { MessageInitShape } from "@bufbuild/protobuf";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { api, errorText } from "./api";
import { CompareBar, SIDE_COLORS } from "./CompareBar";
import { mapValue, marks, pictures, side, sideOf, type Sides, suggested } from "./compare";
import { amount, when } from "./describe";
import { ALL, choices, type Filter, only, onlyCrawled, pathOf, paths, withoutHidden } from "./filter";
import type { AppMap, CompareMapsResponse, EditMapRequestSchema, LearnedApp, SavedMap } from "./gen/app_map_pb";
import type { Session } from "./gen/explorer_pb";
import { graph } from "./graph";
import { Learn, Learned, type Learning } from "./Learn";
import { MapView } from "./MapView";
import { Panel } from "./Panel";
import { fileUrl, pictureUrl } from "./urls";

/** What the page draws: a session, with the app to map, or the saved map called `name`. */
type Source = { connection: string; app: string; name: string };
/** One correction, as `EditMap` takes it. */
export type Change = NonNullable<MessageInitShape<typeof EditMapRequestSchema>["change"]>;

type Listed = Pick<Session, "connectionId" | "serials" | "packages" | "lastCallAtMs">;

const NOTHING: Source = { connection: "", app: "", name: "" };
/** The source as the value of a select. */
const valueOf = (source: Source) => (source.name ? mapValue(source.name) : source.connection);

export function App() {
  const [sessions, setSessions] = useState<Session[]>();
  const [saved, setSaved] = useState<SavedMap[]>([]);
  const [learned, setLearned] = useState<LearnedApp[]>([]);
  const [source, setSource] = useState<Source>(NOTHING);
  const [map, setMap] = useState<AppMap>();
  /** While two sides are compared, `map` is the one both are drawn in. */
  const [sides, setSides] = useState<Sides>();
  const [comparison, setComparison] = useState<{ result: CompareMapsResponse; sides: Sides }>();
  const [filter, setFilter] = useState(ALL);
  const [showHidden, setShowHidden] = useState(false);
  const [selected, setSelected] = useState("");
  const [error, setError] = useState("");
  const [loading, setLoading] = useState(true);
  const request = useRef(0);

  const show = useCallback(async (from: Source, compared?: Sides, app = "") => {
    const mine = ++request.current;
    setLoading(true);
    try {
      const result = compared && (await api.compareMaps({ before: side(compared.before, app), after: side(compared.after, app) }));
      const { map: found } = result ?? await api.getMap(from.name ? { mapName: from.name } : { selection: { connectionIds: [from.connection] }, packageName: from.app });
      if (mine !== request.current) return;
      setMap(found);
      setComparison(result && compared && { result, sides: compared });
      setError("");
    } catch (failure) {
      if (mine === request.current) setError(errorText(failure));
    } finally {
      if (mine === request.current) setLoading(false);
    }
  }, []);

  const open = useCallback((from: Source) => {
    setSource(from);
    setMap(undefined);
    setSides(undefined);
    setComparison(undefined);
    setFilter(ALL);
    setSelected("");
    void show(from);
  }, [show]);

  const list = useCallback(async () => {
    const [found, { maps }, { apps }] = await Promise.all([api.listSessions({}), api.listMaps({}), api.listLearning({})]);
    setSessions(found.sessions);
    setSaved(maps);
    setLearned(apps);
    return found;
  }, []);

  useEffect(() => {
    void (async () => {
      try {
        const found = await list();
        const first = found.openConnectionId || found.sessions[0]?.connectionId;
        if (found.openMapName) open({ ...NOTHING, name: found.openMapName });
        else if (first) open({ connection: first, app: found.openPackageName, name: "" });
        else setLoading(false);
      } catch (failure) {
        setError(errorText(failure));
        setLoading(false);
      }
    })();
  }, [list, open]);

  /** Runs a change of the saved maps; false when it was refused. */
  const change = async (call: () => Promise<void>): Promise<boolean> => {
    try {
      await call();
      setError("");
      return true;
    } catch (failure) {
      setError(errorText(failure));
      return false;
    }
  };
  const refresh = () => change(async () => {
    await list();
    if (source.connection || source.name) await show(source, sides, map?.packageName);
  });
  const compare = (chosen: Sides) => {
    setSides(chosen);
    setSelected("");
    setFilter(ALL);
    void show(source, chosen, map?.packageName);
  };
  const save = (name: string) => change(async () => {
    await api.addToMap({ mapName: name, selection: { connectionIds: [source.connection] }, packageName: map?.packageName });
    await list();
    open({ ...NOTHING, name });
  });
  const edit = (what: Change) => change(async () => {
    const { map: found } = await api.editMap({ mapName: source.name, change: what });
    setMap(found);
    // Merging and separating can change the ids.
    if (what.case !== "rename") setSelected("");
  });
  const learn = (on: boolean, how?: Learning) => change(async () => {
    await api.setLearning({ packageName: map?.packageName, on, mapName: source.name, ...how });
    setLearned((await api.listLearning({})).apps);
  });
  const remove = () => change(async () => {
    await api.deleteMap({ mapName: source.name });
    const { sessions: left } = await list();
    if (left[0]) open({ connection: left[0].connectionId, app: "", name: "" });
    else {
      setSource(NOTHING);
      setMap(undefined);
    }
  });

  const whole = useMemo(() => map && (showHidden ? map : withoutHidden(map)), [map, showHidden]);
  const versions = useVersions(source.name, sides ? undefined : map);
  const colors = useMemo(() => (map ? paths(map) : []), [map]);
  const options = useMemo(() => map && choices(map), [map]);
  const part = useMemo(() => whole && only(whole, filter), [whole, filter]);
  const crawled = useMemo(() => new Set(whole && onlyCrawled(whole)), [whole]);
  const drawn = useMemo(() => whole && part && graph(whole, part, comparison ? sideOf(comparison.result) : pathOf(whole)), [whole, part, comparison]);
  const picture = useMemo(() => (comparison ? pictures(comparison.result, comparison.sides) : (id?: string) => pictureUrl(map?.name ?? "", id)), [comparison, map]);
  const screen = part?.screens.find((one) => one.id === selected);
  const hidden = map?.screens.filter((one) => one.hidden).length ?? 0;
  const session = sessions?.find((one) => one.connectionId === source.connection);
  // A connection asked for by name can be older than the sessions listed.
  const listed: Listed[] = session || !source.connection ? sessions ?? [] : [...(sessions ?? []), { connectionId: source.connection, serials: [], packages: [], lastCallAtMs: 0n }];
  const apps = source.name ? [] : [...new Set([...(session?.packages ?? []), ...(map?.packageName ? [map.packageName] : [])])];
  const drawable = map && map.screens.length > 0;
  const learning = source.name ? learned.find((one) => one.mapName === source.name) : undefined;
  const suggestion = drawable && !sides && suggested(valueOf(source), map, saved, sessions ?? []);

  return (
    <div className="page" onKeyDown={(event) => event.key === "Escape" && setSelected("")}>
      <header className="bar">
        <h1>Tap Explorer</h1>
        {listed.length + saved.length > 0 && (
          <label>
            <span className="sr-only">Map or session</span>
            <select
              value={valueOf(source)}
              onChange={(event) => {
                const value = event.target.value;
                open(value.startsWith("map:") ? { ...NOTHING, name: value.slice(4) } : { connection: value, app: "", name: "" });
              }}
            >
              <Sources source={source} saved={saved} sessions={listed} />
            </select>
          </label>
        )}
        {apps.length > 1 && (
          <Choice label="App" value={source.app || map?.packageName || ""} options={apps} onChange={(app) => open({ connection: source.connection, app, name: "" })} />
        )}
        {drawable && !source.name && !sides && <Save saved={saved.filter((one) => one.packageName === map.packageName)} suggested={map.packageName.split(".").at(-1)!} onSave={save} />}
        {source.name && map && <SavedMenu key={source.name} name={source.name} onDelete={remove} />}
        {source.name && map?.packageName && !sides && !learning && <Learn key={`learn ${source.name}`} onStart={(how) => learn(true, how)} />}
        {suggestion && <button type="button" onClick={() => compare(suggestion)}>Compare…</button>}
        <span className="spacer" />
        {drawn && whole && drawable && (
          <span className="count">{amount(drawn.cards.length, "screen")}, {amount(whole.screens.length - drawn.cards.length, "dialog or menu", "dialogs and menus")}</span>
        )}
        <button type="button" onClick={() => void refresh()} disabled={loading || !sessions}>{loading ? "Loading…" : "Refresh"}</button>
      </header>
      {sides && (
        <CompareBar
          sides={sides}
          options={<Sources source={source} saved={saved} sessions={listed} versions={source.name ? versions : []} />}
          result={comparison?.result}
          selected={selected}
          onSides={compare}
          onSelect={setSelected}
          onClose={() => open(source)}
        />
      )}
      {drawable && !sides && (
        <Filters
          paths={colors}
          options={options!}
          filter={filter}
          onChange={setFilter}
          hidden={hidden}
          showHidden={showHidden}
          onShowHidden={setShowHidden}
        />
      )}
      {error && <p className="strip strip-bad" role="alert">{error}</p>}
      {learning && !sides && <Learned app={learning} onStop={() => void learn(false)} />}
      {drawable && map.issues.length > 0 && (
        <details className="strip">
          <summary>Parts of this map may be missing ({map.issues.length})</summary>
          <Issues map={map} />
        </details>
      )}
      {map && map.edits.length > 0 && (
        <details className="strip strip-plain">
          <summary>{amount(map.edits.length, "correction")}</summary>
          <ul className="edits">
            {map.edits.toReversed().map((one) => (
              <li key={one.id}>
                <span>{one.summary}</span>
                <small>{when(Number(one.atMs))}</small>
                <button type="button" className="link" onClick={() => void edit({ case: "undoEditId", value: one.id })}>Undo</button>
              </li>
            ))}
          </ul>
        </details>
      )}
      <main>
        {drawable && part && drawn ? (
          <MapView
            map={part}
            graph={drawn}
            colors={comparison ? SIDE_COLORS : new Map(colors.map((one) => [one.id, one.color]))}
            marks={comparison && marks(comparison.result.changes, drawn.cardOf)}
            picture={picture}
            filtered={part !== whole}
            crawled={crawled}
            selected={drawn.cardOf.get(selected) ?? ""}
            onSelect={setSelected}
          />
        ) : (
          <div className="empty" aria-live="polite">{!loading && !error && <Empty map={map} />}</div>
        )}
        {part && screen && <Panel key={screen.id} map={part} screen={screen} crawled={crawled.has(screen.id)} picture={picture} change={comparison?.result.changes.find((one) => one.screenId === screen.id)} onSelect={setSelected} onEdit={source.name && !sides ? edit : undefined} />}
      </main>
    </div>
  );
}

/** The versions in the saved map `name`, as last drawn on its own: a comparison replaces the map. */
function useVersions(name: string, map?: AppMap): string[] {
  const [known, setKnown] = useState<{ name: string; versions: string[] }>({ name: "", versions: [] });
  useEffect(() => {
    if (map?.name) setKnown({ name: map.name, versions: choices(map).versions });
  }, [map]);
  return known.name === name ? known.versions : [];
}

/** The options of a select that names a saved map, one of `versions` of the open map, or a session. */
function Sources({ source, saved, sessions, versions = [] }: { source: Source; saved: SavedMap[]; sessions: Listed[]; versions?: string[] }) {
  return (
    <>
      {source.name && !saved.some((one) => one.name === source.name) && <option value={mapValue(source.name)}>{source.name}</option>}
      {versions.length > 0 && (
        <optgroup label={`Versions in ${source.name}`}>
          {versions.map((one) => <option key={one} value={mapValue(source.name, one)}>{source.name} · {one}</option>)}
        </optgroup>
      )}
      {saved.length > 0 && (
        <optgroup label="Saved maps">
          {saved.map((one) => <option key={one.name} value={mapValue(one.name)}>{one.name} · {one.packageName}</option>)}
        </optgroup>
      )}
      <optgroup label="Sessions">
        {sessions.map((one) => (
          <option key={one.connectionId} value={one.connectionId}>
            {[one.lastCallAtMs ? when(Number(one.lastCallAtMs)) : "", one.packages.join(", "), one.serials.join(", ") || one.connectionId].filter(Boolean).join(" · ")}
          </option>
        ))}
      </optgroup>
    </>
  );
}

function Choice(props: { label: string; value: string; options: string[]; all?: string; onChange: (value: string) => void }) {
  return (
    <label className="choice">
      <span>{props.label}</span>
      <select value={props.value} onChange={(event) => props.onChange(event.target.value)}>
        {props.all && <option value="">{props.all}</option>}
        {props.options.map((one) => <option key={one}>{one}</option>)}
      </select>
    </label>
  );
}

function Filters(props: {
  paths: ReturnType<typeof paths>;
  options: ReturnType<typeof choices>;
  filter: Filter;
  onChange: (filter: Filter) => void;
  hidden: number;
  showHidden: boolean;
  onShowHidden: (show: boolean) => void;
}) {
  const { filter, options } = props;
  const set = (part: Partial<Filter>) => props.onChange({ ...filter, ...part });
  return (
    <div className="bar filters" role="group" aria-label="Show">
      <div className="chips" role="group" aria-label="Devices">
        {props.paths.map((one) => (
          <button key={one.id} type="button" className="chip" aria-pressed={filter.path === one.id} onClick={() => set({ path: filter.path === one.id ? "" : one.id })}>
            <i style={{ background: one.color }} />
            {one.label}
            {one.startedAtMs && <small>{when(one.startedAtMs)}</small>}
          </button>
        ))}
      </div>
      {options.versions.length > 0 && <Choice label="Version" value={filter.version} options={options.versions} all="All" onChange={(version) => set({ version })} />}
      {options.languages.length > 0 && <Choice label="Language" value={filter.language} options={options.languages} all="All" onChange={(language) => set({ language })} />}
      {options.themes.length > 0 && <Choice label="Theme" value={filter.theme} options={options.themes} all="All" onChange={(theme) => set({ theme })} />}
      {options.walkers.length > 0 && <Choice label="Walked by" value={filter.walker} options={options.walkers} all="All" onChange={(walker) => set({ walker })} />}
      {props.hidden > 0 && (
        <label className="check">
          <input type="checkbox" checked={props.showHidden} onChange={(event) => props.onShowHidden(event.target.checked)} />
          Show {amount(props.hidden, "hidden screen")}
        </label>
      )}
    </div>
  );
}

/** Adds the session to a new or an existing map. */
function Save({ saved, suggested, onSave }: { saved: SavedMap[]; suggested: string; onSave: (name: string) => Promise<boolean> }) {
  const [name, setName] = useState<string>();
  const [busy, setBusy] = useState(false);
  if (name === undefined) return <button type="button" onClick={() => setName(saved[0]?.name ?? suggested)}>Save to a map…</button>;
  return (
    <form
      className="save"
      onSubmit={async (event) => {
        event.preventDefault();
        setBusy(true);
        await onSave(name);
        setBusy(false);
      }}
    >
      <label>
        <span className="sr-only">Map name</span>
        <input autoFocus required pattern="[A-Za-z0-9._\-]{1,80}" title="1 to 80 letters, digits, dots, dashes and underscores" list="maps" value={name} onChange={(event) => setName(event.target.value)} />
      </label>
      <datalist id="maps">{saved.map((one) => <option key={one.name}>{one.name}</option>)}</datalist>
      <button type="submit" disabled={busy}>{busy ? "Saving…" : saved.some((one) => one.name === name) ? "Add" : "Create"}</button>
      <button type="button" className="quiet" onClick={() => setName(undefined)}>Cancel</button>
    </form>
  );
}

function SavedMenu({ name, onDelete }: { name: string; onDelete: () => void }) {
  const [asked, setAsked] = useState(false);
  if (asked) {
    return (
      <span className="save" role="group" aria-label={`Delete ${name}?`}>
        Delete this map and its pictures?
        <button type="button" className="bad" autoFocus onClick={onDelete}>Delete</button>
        <button type="button" className="quiet" onClick={() => setAsked(false)}>Keep</button>
      </span>
    );
  }
  return (
    <span className="save">
      <a className="link" href={fileUrl(name)} download>Export</a>
      <button type="button" className="link" onClick={() => setAsked(true)}>Delete…</button>
    </span>
  );
}

/** Each message once: many paths can miss the same thing. */
function Issues({ map }: { map: AppMap }) {
  const messages = map.issues.map((issue) => issue.message);
  return (
    <ul>
      {[...new Set(messages)].map((message) => {
        const count = messages.filter((other) => other === message).length;
        return <li key={message}>{message}{count > 1 && ` · ${count} times`}</li>;
      })}
    </ul>
  );
}

function Empty({ map }: { map?: AppMap }) {
  if (!map) {
    return (
      <>
        <h2>No sessions yet</h2>
        <p>Run a test, use Tap Studio or let an agent drive a device, then press Refresh.</p>
      </>
    );
  }
  return (
    <>
      <h2>No screens were kept in this session</h2>
      <p>A map is drawn from the screens Tap keeps before each step. It does so only when asked. Name your app and run the tests again:</p>
      <pre>TAP_SCREENS=com.example.app pytest</pre>
      <p>Without a test runner, set <code>EvidencePolicy(before_input=True)</code> on the device.</p>
      {map.issues.length > 0 && <Issues map={map} />}
    </>
  );
}
