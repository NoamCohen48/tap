import { useEffect, useRef, useState } from "react";
import { api, denied, errorText } from "./api";
import type { Attempt, State } from "./gen/test_ui_pb";

const RETRY_MS = 1000;

export type Followed<T> = { value?: T; error: string; denied: boolean };

/** Follows a stream of whole states: the newest one is all there is to know. Opens it again after a break. */
function useStream<T>(open: (signal: AbortSignal) => AsyncIterable<T>, key: string): Followed<T> {
  const [held, setHeld] = useState<Followed<T> & { key: string }>({ error: "", denied: false, key });
  const opener = useRef(open);
  opener.current = open;
  useEffect(() => {
    const abort = new AbortController();
    (async () => {
      while (!abort.signal.aborted) {
        let error: unknown = new Error("The connection to tap-test ended");
        try {
          for await (const value of opener.current(abort.signal)) setHeld({ value, error: "", denied: false, key });
        } catch (failure) {
          error = failure;
        }
        if (abort.signal.aborted) return;
        setHeld((before) => ({ ...before, error: errorText(error), denied: denied(error), key }));
        if (denied(error)) return;
        await new Promise((resolve) => setTimeout(resolve, RETRY_MS));
      }
    })();
    return () => abort.abort();
  }, [key]);
  return held.key === key ? held : { error: "", denied: false };
}

export const useProject = (): Followed<State> => useStream((signal) => api.watch({}, { signal }), "");

/** The newest run of a test. */
export const useAttempt = (testId: string): Followed<Attempt> => useStream((signal) => api.watchAttempt({ testId }, { signal }), testId);

/** What [load] gives for [key], again whenever the key changes; undefined until then. An empty key loads nothing. */
export function useLoaded<T>(key: string, load: (signal: AbortSignal) => Promise<T>): { value?: T; error: string } {
  const [held, setHeld] = useState<{ key: string; value?: T; error: string }>({ key: "", error: "" });
  const loader = useRef(load);
  loader.current = load;
  useEffect(() => {
    if (!key) return;
    const abort = new AbortController();
    loader.current(abort.signal).then(
      (value) => abort.signal.aborted || setHeld({ key, value, error: "" }),
      (error) => abort.signal.aborted || setHeld({ key, error: errorText(error) }),
    );
    return () => abort.abort();
  }, [key]);
  return held.key === key ? held : { error: "" };
}

/** The current time, moving on only while [on]. */
export function useNow(on: boolean): number {
  const [now, setNow] = useState(Date.now);
  useEffect(() => {
    if (!on) return;
    setNow(Date.now());
    const timer = setInterval(() => setNow(Date.now()), 200);
    return () => clearInterval(timer);
  }, [on]);
  return now;
}
