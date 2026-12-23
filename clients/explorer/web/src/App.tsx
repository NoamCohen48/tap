import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { api, errorText } from "./api";
import { when } from "./describe";
import type { AppMap } from "./gen/app_map_pb";
import type { Session } from "./gen/explorer_pb";
import { graph } from "./graph";
import { MapView } from "./MapView";
import { Panel } from "./Panel";

const LANE_COLORS = 6;

export function App() {
  const [sessions, setSessions] = useState<Session[]>();
  const [connection, setConnection] = useState("");
  const [app, setApp] = useState("");
  const [map, setMap] = useState<AppMap>();
  const [lane, setLane] = useState("");
  const [selected, setSelected] = useState("");
  const [error, setError] = useState("");
  const [loading, setLoading] = useState(true);
  const request = useRef(0);

  const show = useCallback(async (connectionId: string, packageName: string) => {
    const mine = ++request.current;
    setLoading(true);
    try {
      const { map: found } = await api.getMap({ selection: { connectionIds: [connectionId] }, packageName });
      if (mine !== request.current) return;
      setMap(found);
      setError("");
    } catch (failure) {
      if (mine === request.current) setError(errorText(failure));
    } finally {
      if (mine === request.current) setLoading(false);
    }
  }, []);

  const open = useCallback((connectionId: string, packageName = "") => {
    setConnection(connectionId);
    setApp(packageName);
    setMap(undefined);
    setLane("");
    setSelected("");
    void show(connectionId, packageName);
  }, [show]);

  useEffect(() => {
    void (async () => {
      try {
        const found = await api.listSessions({});
        setSessions(found.sessions);
        const first = found.openConnectionId || found.sessions[0]?.connectionId;
        if (first) open(first, found.openPackageName);
        else setLoading(false);
      } catch (failure) {
        setError(errorText(failure));
        setLoading(false);
      }
    })();
  }, [open]);

  const refresh = async () => {
    try {
      setSessions((await api.listSessions({})).sessions);
    } catch (failure) {
      return setError(errorText(failure));
    }
    if (connection) await show(connection, app);
  };

  const drawn = useMemo(() => map && graph(map), [map]);
  const colors = useMemo(() => new Map(map?.lanes.map((one, index) => [one.id, `var(--lane-${(index % LANE_COLORS) + 1})`])), [map]);
  const screen = map?.screens.find((one) => one.id === selected);
  const session = sessions?.find((one) => one.connectionId === connection);
  // A connection asked for by name can be older than the sessions listed.
  const listed = session || !connection ? sessions ?? [] : [...(sessions ?? []), { connectionId: connection, serials: [], packages: [], lastCallAtMs: 0n }];
  const apps = [...new Set([...(session?.packages ?? []), ...(map?.packageName ? [map.packageName] : [])])];

  return (
    <div className="page" onKeyDown={(event) => event.key === "Escape" && setSelected("")}>
      <header className="bar">
        <h1>Tap Explorer</h1>
        {listed.length > 0 && (
          <label>
            <span className="sr-only">Session</span>
            <select value={connection} onChange={(event) => open(event.target.value)}>
              {listed.map((one) => (
                <option key={one.connectionId} value={one.connectionId}>
                  {[one.lastCallAtMs ? when(Number(one.lastCallAtMs)) : "", one.packages.join(", "), one.serials.join(", ") || one.connectionId].filter(Boolean).join(" · ")}
                </option>
              ))}
            </select>
          </label>
        )}
        {apps.length > 1 && (
          <label>
            <span className="sr-only">App</span>
            <select value={app || map?.packageName} onChange={(event) => open(connection, event.target.value)}>
              {apps.map((name) => <option key={name}>{name}</option>)}
            </select>
          </label>
        )}
        {map && map.lanes.length > 0 && (
          <div className="chips" role="group" aria-label="Devices">
            {map.lanes.map((one) => (
              <button key={one.id} type="button" className="chip" aria-pressed={lane === one.id} onClick={() => setLane(lane === one.id ? "" : one.id)}>
                <i style={{ background: colors.get(one.id) }} />
                {one.serial}
                {map.lanes.filter((other) => other.serial === one.serial).length > 1 && <small>{when(Number(one.startedAtMs))}</small>}
              </button>
            ))}
          </div>
        )}
        <span className="spacer" />
        {drawn && map && map.screens.length > 0 && (
          <span className="count">{amount(drawn.cards.length, "screen")}, {amount(map.screens.length - drawn.cards.length, "dialog or menu", "dialogs and menus")}</span>
        )}
        <button type="button" onClick={() => void refresh()} disabled={loading || !sessions}>{loading ? "Loading…" : "Refresh"}</button>
      </header>
      {error && <p className="strip strip-bad" role="alert">{error}</p>}
      {map && map.screens.length > 0 && map.issues.length > 0 && (
        <details className="strip">
          <summary>Parts of this map may be missing ({map.issues.length})</summary>
          <ul>{map.issues.map((issue, index) => <li key={index}>{issue.message}</li>)}</ul>
        </details>
      )}
      <main>
        {map && drawn && map.screens.length > 0 ? (
          <MapView map={map} graph={drawn} colors={colors} lane={lane} selected={drawn.cardOf.get(selected) ?? ""} onSelect={setSelected} />
        ) : (
          <div className="empty" aria-live="polite">{!loading && !error && <Empty map={map} />}</div>
        )}
        {map && screen && <Panel key={screen.id} map={map} screen={screen} onSelect={setSelected} />}
      </main>
    </div>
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
      {map.issues.length > 0 && <ul>{map.issues.map((issue, index) => <li key={index}>{issue.message}</li>)}</ul>}
    </>
  );
}

const amount = (count: number, one: string, many = `${one}s`) => `${count} ${count === 1 ? one : many}`;
