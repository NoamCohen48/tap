// Streams and polls the page keeps open: activity (always), status and devices (polled), the
// tiles' screens, and everything about the opened device.

import { useCallback, useEffect, useRef, useState, useSyncExternalStore } from "react";
import { ActivityStore } from "./activity";
import { aborted, api, denied, errorText, permanent, sleep } from "./api";
import type { ListDevicesResponse } from "./gen/device_pb";
import type { ActionPictures, DeviceUpdate, StatusResponse } from "./gen/watcher_pb";
import { LogStore } from "./log";
import { PerfStore } from "./perf";
import { ScreenHub } from "./screens";
import { FrameBuffer, type Limits } from "./video";

export const store = new ActivityStore();

export type StreamState = { connected: boolean; error: string; denied: boolean };

/** Follows the back end's activity stream for the page's lifetime, resuming after the last seq. */
export function useActivity(): StreamState {
  const [state, setState] = useState<StreamState>({ connected: false, error: "", denied: false });
  useEffect(() => {
    const abort = new AbortController();
    (async () => {
      let retryMs = 500;
      while (!abort.signal.aborted) {
        try {
          let first = true;
          for await (const response of api.watch({ afterSeq: store.lastSeq }, { signal: abort.signal })) {
            store.receive(response, first);
            if (first) setState({ connected: true, error: "", denied: false });
            first = false;
            retryMs = 500;
          }
          setState({ connected: false, error: "The activity stream ended", denied: false });
        } catch (error) {
          if (aborted(error) || abort.signal.aborted) return;
          setState({ connected: false, error: errorText(error), denied: denied(error) });
          if (permanent(error)) return;
        }
        await sleep(retryMs, abort.signal);
        retryMs = Math.min(retryMs * 2, 5000);
      }
    })();
    return () => abort.abort();
  }, []);
  return state;
}

/** Re-renders when the activity store changes. */
export function useStore(): number {
  return useSyncExternalStore(store.subscribe, store.getVersion);
}

/** Calls [load] now and every [intervalMs]; keeps the last value and the last error. */
export function usePoll<T>(load: (signal: AbortSignal) => Promise<T>, intervalMs: number): { value?: T; error: string; denied: boolean; refresh: () => void } {
  const [value, setValue] = useState<T>();
  const [error, setError] = useState("");
  const [refused, setRefused] = useState(false);
  const [tick, setTick] = useState(0);
  const loader = useRef(load);
  loader.current = load;
  useEffect(() => {
    const abort = new AbortController();
    (async () => {
      while (!abort.signal.aborted) {
        try {
          const next = await loader.current(abort.signal);
          if (abort.signal.aborted) return;
          setValue(next);
          setError("");
        } catch (failure) {
          if (abort.signal.aborted) return;
          setError(errorText(failure));
          setRefused(denied(failure));
          if (permanent(failure)) return;
        }
        await sleep(intervalMs, abort.signal);
      }
    })();
    return () => abort.abort();
  }, [intervalMs, tick]);
  const refresh = useCallback(() => setTick((n) => n + 1), []);
  return { value, error, denied: refused, refresh };
}

/** A back end that hangs is out of reach too, not only one that refuses the connection. */
const STATUS_TIMEOUT_MS = 5000;

export const useStatus = () => usePoll<StatusResponse>((signal) => api.status({}, { signal, timeoutMs: STATUS_TIMEOUT_MS }), 2000);
export const useDevices = () => usePoll<ListDevicesResponse>((signal) => api.listDevices({}, { signal }), 5000);

const RENDER_MS = 250;

/** What the page holds of the opened device. The stores change in place: see [DeviceFeed.versions]. */
export type DeviceStores = {
  serial: string;
  buffer: FrameBuffer;
  log: LogStore;
  perf: PerfStore;
  /** The screen around each call, by [Action.key]. */
  pictures: Map<string, ActionPictures>;
};

type Part = "video" | "log" | "perf" | "pictures";

export type DeviceFeed = DeviceStores & {
  /** One per store, bumped at most every 250 ms while it changes: a still screen re-renders nothing. */
  versions: Record<Part, number>;
  video: { state: "connecting" | "streaming" | "unavailable"; error: string };
  /** Why the stream itself is down; empty while it runs. */
  error: string;
};

const NO_VERSIONS: DeviceFeed["versions"] = { video: 0, log: 0, perf: 0, pictures: 0 };
const CONNECTING: DeviceFeed["video"] = { state: "connecting", error: "" };

/** Folds one update of the device stream into [stores]; says which of them changed. */
export function receiveDevice(stores: DeviceStores, update: DeviceUpdate["update"], firstLog: boolean): Part | undefined {
  switch (update.case) {
    case "video":
      return stores.buffer.receive(update.value) ? "video" : undefined;
    case "log":
      return stores.log.receive(update.value, firstLog) ? "log" : undefined;
    case "performance":
      return stores.perf.receive(update.value) ? "perf" : undefined;
    case "pictures":
      stores.pictures.set(`${update.value.clientConnectionId}:${update.value.eventSeq}`, update.value);
      return "pictures";
  }
  return undefined;
}

/**
 * Everything about the opened device over one stream: its retained video then live, its log, what
 * performance captures read and the pictures around each action. It resumes after a break. A new
 * video stream (rotation, capture restart) continues the same buffer as a new segment. [onFrames]
 * runs synchronously after new frames (the live player), outside React. Remount per serial.
 */
export function useDevice(serial: string, limits: Limits | undefined, onFrames: (buffer: FrameBuffer) => void): DeviceFeed {
  const [stores] = useState<DeviceStores>(() => ({ serial, buffer: new FrameBuffer(limits), log: new LogStore(), perf: new PerfStore(), pictures: new Map() }));
  const [versions, setVersions] = useState(NO_VERSIONS);
  const [video, setVideo] = useState(CONNECTING);
  const [error, setError] = useState("");
  const listener = useRef(onFrames);
  listener.current = onFrames;
  if (limits) stores.buffer.limits = limits;

  useEffect(() => {
    const abort = new AbortController();
    const changed = new Set<Part>();
    let timer: ReturnType<typeof setTimeout> | undefined;
    const render = () => {
      timer = undefined;
      const parts = [...changed];
      changed.clear();
      setVersions((current) => {
        const next = { ...current };
        for (const part of parts) next[part]++;
        return next;
      });
    };
    (async () => {
      let retryMs = 1000;
      while (!abort.signal.aborted) {
        try {
          let firstLog = true;
          for await (const { update } of api.watchDevice({ serial, logAfterSeq: stores.log.lastSeq, performanceAfterSeq: stores.perf.lastSeq }, { signal: abort.signal })) {
            const part = receiveDevice(stores, update, firstLog);
            if (update.case === "log") firstLog = false;
            if (update.case === "video") setVideo((current) => (current.state === "streaming" ? current : { state: "streaming", error: "" }));
            else if (update.case === "videoError") setVideo({ state: "unavailable", error: update.value });
            // Drawn once all that was retained is here: opening shows the newest frame, not a replay.
            if (update.case === "video" && !update.value.more) listener.current(stores.buffer);
            if (part) {
              changed.add(part);
              timer ??= setTimeout(render, RENDER_MS);
            }
            retryMs = 1000;
            setError("");
          }
        } catch (failure) {
          if (aborted(failure) || abort.signal.aborted) return;
          setError(errorText(failure));
          setVideo({ state: "unavailable", error: errorText(failure) });
          if (permanent(failure)) return;
        }
        await sleep(retryMs, abort.signal);
        retryMs = Math.min(retryMs * 2, 10000);
      }
    })();
    return () => {
      abort.abort();
      clearTimeout(timer);
    };
  }, [serial, stores]);

  return { ...stores, versions, video, error };
}

export function useScreens(serials: string[]): ScreenHub {
  const hub = useRef(new ScreenHub());
  const key = serials.join("\n");
  useEffect(() => {
    const wanted = key ? key.split("\n") : [];
    if (!wanted.length) return;
    const abort = new AbortController();
    (async () => {
      let retryMs = 1000;
      while (!abort.signal.aborted) {
        try {
          for await (const update of api.watchScreens({ serials: wanted }, { signal: abort.signal })) {
            hub.current.receive(update);
            retryMs = 1000;
          }
        } catch (failure) {
          if (aborted(failure) || abort.signal.aborted) return;
          hub.current.fail(wanted, errorText(failure));
          if (permanent(failure)) return;
        }
        await sleep(retryMs, abort.signal);
        retryMs = Math.min(retryMs * 2, 10000);
      }
    })();
    return () => abort.abort();
  }, [key]);
  return hub.current;
}

/** How long a break lasts before the page says so: most reconnects are quicker. */
const LOST_AFTER_MS = 1500;

/** When what the page shows stopped being current (epoch ms); undefined while [lost] is false. */
export function useLostAt(lost: boolean): number | undefined {
  const [at, setAt] = useState<number>();
  useEffect(() => {
    if (!lost) return;
    const since = Date.now();
    const timer = setTimeout(() => setAt(since), LOST_AFTER_MS);
    return () => {
      clearTimeout(timer);
      setAt(undefined);
    };
  }, [lost]);
  return at;
}

/** False while the tab is hidden (another tab, a minimised window). */
export function usePageVisible(): boolean {
  const [visible, setVisible] = useState(() => document.visibilityState !== "hidden");
  useEffect(() => {
    const onChange = () => setVisible(document.visibilityState !== "hidden");
    document.addEventListener("visibilitychange", onChange);
    return () => document.removeEventListener("visibilitychange", onChange);
  }, []);
  return visible;
}

/** The current time, refreshed every [ms] (for "12 s ago" labels). */
export function useNow(ms = 1000): number {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    const timer = setInterval(() => setNow(Date.now()), ms);
    return () => clearInterval(timer);
  }, [ms]);
  return now;
}
