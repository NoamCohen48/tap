// The page: a top bar (views, daemon status), then Devices or Library. Devices is the wall of
// every device until one is opened; then the device pane beside that device's view.

import { useCallback, useEffect, useMemo, useRef, useState, type CSSProperties } from "react";
import { api } from "./api";
import { DeviceView, type Lost, type Opening } from "./DeviceView";
import { FleetPane } from "./FleetPane";
import { fleet } from "./fleet";
import { RecordingKind, type Recording } from "./gen/watcher_pb";
import { store, useActivity, useDevices, useLostAt, useNow, usePageVisible, usePoll, useScreens, useStatus, useStore } from "./hooks";
import { clock } from "@parts/format";
import * as Icon from "./icons";
import { Library } from "./Library";
import { parseHash, type View } from "./route";
import { ScreensContext } from "./screens";
import { openingFailure } from "./steps";
import { Wall } from "./Wall";

type Toast = { id: number; message: string; failed: boolean; recording?: Recording };

const SCREENS_KEY = "tap-watcher.live-screens";
const fromHash = () => parseHash(window.location.hash);

function screensWanted(): boolean {
  try {
    return globalThis.localStorage?.getItem(SCREENS_KEY) !== "off";
  } catch {
    return true;
  }
}

export function App() {
  const [view, setView] = useState<View>(() => fromHash().view);
  const [opened, setOpened] = useState<Opening>(() => ({ serial: fromHash().serial }));
  const [libraryId, setLibraryId] = useState("");
  const [toast, setToast] = useState<Toast>();
  const [liveScreens, setLiveScreens] = useState(screensWanted);
  const [paneWidth, setPaneWidth] = useState(200);
  const ticking = useNow(1000);
  const serial = opened.serial;

  useStore();
  const activity = useActivity();
  const status = useStatus();
  const devices = useDevices();
  const library = usePoll((signal) => api.listRecordings({}, { signal }), view === "library" ? 5000 : 30000);

  const goTo = useRef<(serial: string) => void>(() => undefined);
  // Deep link: #/live, #/live/<serial>, #/library. Opening a device or a view adds to the
  // history, so back returns to the wall.
  useEffect(() => {
    const onHash = () => {
      const target = fromHash();
      setView(target.view);
      if (target.view === "live") goTo.current(target.serial);
    };
    window.addEventListener("hashchange", onHash);
    return () => window.removeEventListener("hashchange", onHash);
  }, []);
  useEffect(() => {
    const next = `#/${view}${view === "live" && serial ? `/${encodeURIComponent(serial)}` : ""}`;
    if (!window.location.hash) window.history.replaceState(null, "", next);
    else if (window.location.hash !== next) window.history.pushState(null, "", next);
  }, [view, serial]);

  const inventory = devices.value?.devices;
  // store.version: the activity store is mutable; this re-derives on every change.
  const everyDevice = useMemo(
    () => fleet(inventory ?? [], store.connections.values(), (s) => store.device(s), (s) => store.owner(s)),
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [inventory, store.version],
  );

  // One stream for every tile's screen, while the wall or the pane shows them, screens are on
  // and the tab is visible: a hidden tab closes it, so the devices stop encoding for it.
  const pageVisible = usePageVisible();
  const screenSerials = useMemo(
    () => (view === "live" && liveScreens && pageVisible ? everyDevice.filter((entry) => entry.streamable && entry.serial !== serial).map((entry) => entry.serial) : []),
    [view, liveScreens, pageVisible, everyDevice, serial],
  );
  const screens = useScreens(screenSerials);

  const history = status.value?.history;
  const limits = useMemo(() => (history ? { maxSeconds: history.maxSeconds, maxBytes: Number(history.maxBytes) } : undefined), [history?.maxSeconds, history?.maxBytes]);
  const keptMs = (limits?.maxSeconds ?? 120) * 1000;
  // Opening a device shows its newest failure this viewer has not seen, and marks what happened
  // so far as seen. A page loaded on a device marks nothing: its history is not in yet.
  const open = useCallback(
    (next: string) => {
      setOpened({ serial: next, openOn: openingFailure(store.unseen(next), Date.now(), keptMs)?.key });
      store.markSeen(next, Date.now());
    },
    [keptMs],
  );
  // The address changed: to a device, unless it is the opened one, or to the wall.
  goTo.current = (next) => {
    if (next === serial) return;
    if (next) open(next);
    else setOpened({ serial: "" });
  };
  const toWall = useCallback(() => setOpened({ serial: "" }), []);
  const stepDevice = useCallback(
    (dir: 1 | -1) => {
      if (!everyDevice.length) return;
      const index = everyDevice.findIndex((entry) => entry.serial === serial);
      open(everyDevice[(index < 0 ? 0 : index + dir + everyDevice.length) % everyDevice.length].serial);
    },
    [everyDevice, serial, open],
  );
  // G: back to the wall; [ and ]: the previous or next device, in the wall's order.
  useEffect(() => {
    if (view !== "live") return;
    const onKey = (event: KeyboardEvent) => {
      if (event.ctrlKey || event.metaKey || event.altKey || (event.target instanceof HTMLElement && event.target.closest("input, textarea, select"))) return;
      if ((event.key === "g" || event.key === "G") && serial) toWall();
      else if (event.key === "[" || event.key === "]") stepDevice(event.key === "]" ? 1 : -1);
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [view, serial, stepDevice, toWall]);

  const switchScreens = useCallback((on: boolean) => {
    setLiveScreens(on);
    try {
      globalThis.localStorage?.setItem(SCREENS_KEY, on ? "on" : "off");
    } catch {
      // Not remembered in a private window.
    }
  }, []);

  const notify = useCallback((message: string, failed = false, recording?: Recording) => {
    setToast({ id: Date.now(), message, failed, recording });
  }, []);
  useEffect(() => {
    if (!toast) return;
    const timer = setTimeout(() => setToast(undefined), toast.failed ? 8000 : 5000);
    return () => clearTimeout(timer);
  }, [toast]);

  const refreshLibrary = library.refresh;
  const onSaved = useCallback(
    (recording: Recording) => {
      refreshLibrary();
      notify(`${recording.kind === RecordingKind.CLIP ? "Clip" : "Recording"} saved`, false, recording);
    },
    [refreshLibrary, notify],
  );

  const recordings = status.value?.recordings;
  const recordingSerials = useMemo(() => new Set(recordings?.map((entry) => entry.serial)), [recordings]);

  // Out of reach: nothing shown is current any more, so clocks stop and tiles say so.
  const daemon = status.value;
  const watcherLost = Boolean(status.error || activity.error);
  const lostAt = useLostAt(watcherLost || (daemon !== undefined && !daemon.daemonConnected));
  const lost = useMemo<Lost | undefined>(() => (lostAt === undefined ? undefined : { at: lostAt, watcher: watcherLost }), [lostAt, watcherLost]);
  const now = lostAt ?? ticking;
  const names = useMemo(() => new Map(everyDevice.map((entry) => [entry.serial, entry.name])), [everyDevice]);

  if (status.denied || activity.denied) {
    return (
      <main className="gate">
        <Icon.Logo />
        <h1>Open the login link</h1>
        <p>
          This page needs the one-time login URL that <code>tap-watcher</code> printed when it started.
        </p>
      </main>
    );
  }

  const health = lost?.watcher
    ? { tone: "bad", text: "Watcher unreachable", title: status.error || activity.error }
    : !daemon
      ? { tone: "wait", text: "Connecting", title: "" }
      : daemon.daemonConnected
        ? { tone: "ok", text: "Connected", title: "The watcher is connected to the Tap daemon" }
        : { tone: "bad", text: "Daemon unreachable", title: daemon.daemonError };

  const index = everyDevice.findIndex((entry) => entry.serial === serial);
  const saved = library.value?.recordings.length ?? 0;

  return (
    <div className={`app${lost ? " stale" : ""}`}>
      <header className="topbar">
        <span className="brand">
          <Icon.Logo /> <span>Tap Watch</span>
        </span>
        <nav className="tabs" aria-label="View">
          <button
            aria-current={view === "live" ? "page" : undefined}
            onClick={() => {
              if (view === "live") toWall();
              else setView("live");
            }}
          >
            Devices
          </button>
          <button aria-current={view === "library" ? "page" : undefined} onClick={() => setView("library")}>
            Library {saved > 0 && <span className="count">{saved}</span>}
          </button>
        </nav>
        <span className="spacer" />
        {recordings && recordings.length > 0 && (
          <span className="health rec" title="Recordings run on the watcher; closing this tab does not stop them.">
            <span className="dot" />
            Recording {recordings.length === 1 ? (everyDevice.find((entry) => entry.serial === recordings[0].serial)?.name ?? recordings[0].serial) : `${recordings.length} devices`}
          </span>
        )}
        <span className={`health ${health.tone}`} title={health.title} role="status">
          <span className="dot" /> <span>{health.text}</span>
        </span>
      </header>
      {lost?.watcher && (
        <p className="banner" role="alert">
          <Icon.Alert />
          <span>
            Lost connection to the watcher at {clock(lost.at)}. Reconnecting. If <code>tap-watcher</code> was stopped, start it again and open the link it prints.
          </span>
        </p>
      )}
      {daemon && !daemon.daemonConnected && daemon.daemonError && !lost?.watcher && (
        <p className="banner" role="alert">
          <Icon.Alert />
          <span>
            {daemon.daemonError}. Start it with <code>tap start</code>; the watcher reconnects on its own.
          </span>
        </p>
      )}
      <ScreensContext value={screens}>
        {view === "library" ? (
          <main className="library-view">
            <Library library={library.value} error={library.error} names={names} selected={libraryId} onSelect={setLibraryId} onChanged={library.refresh} notify={notify} />
          </main>
        ) : serial ? (
          <main className="live" style={{ "--pane": `${paneWidth}px` } as CSSProperties}>
            <FleetPane devices={everyDevice} current={serial} now={now} lostAt={lostAt} live={liveScreens} recording={recordingSerials} onOpen={open} onWidth={setPaneWidth} />
            <DeviceView
              key={serial}
              serial={serial}
              entry={everyDevice[index]}
              listed={inventory !== undefined}
              index={index}
              count={everyDevice.length}
              limits={limits}
              opening={opened}
              lost={lost}
              recording={recordings?.find((entry) => entry.serial === serial)}
              onRecordingChanged={status.refresh}
              onSaved={onSaved}
              notify={notify}
              onWall={toWall}
              onStepDevice={stepDevice}
            />
          </main>
        ) : (
          <main className="live-wall">
            <Wall devices={everyDevice} listed={inventory !== undefined} now={now} lostAt={lostAt} live={liveScreens} recording={recordingSerials} onLive={switchScreens} onOpen={open} />
          </main>
        )}
      </ScreensContext>
      {toast && (
        <div key={toast.id} className={`toast${toast.failed ? " bad" : ""}`} role={toast.failed ? "alert" : "status"}>
          {toast.failed ? <Icon.Alert /> : <Icon.Check />}
          <span>{toast.message}</span>
          {toast.recording && (
            <button
              className="link"
              onClick={() => {
                setLibraryId(toast.recording!.id);
                setView("library");
                setToast(undefined);
              }}
            >
              Open in library
            </button>
          )}
          <button className="icon-button" aria-label="Dismiss" onClick={() => setToast(undefined)}>
            <Icon.Close />
          </button>
        </div>
      )}
    </div>
  );
}
