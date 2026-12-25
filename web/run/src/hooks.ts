import { useEffect, useRef, useState } from "react";
import { useAccess } from "./access";

/** What [load] gives for [key], again whenever the key changes; undefined until then. An empty key loads nothing. */
export function useLoaded<T>(key: string, load: (signal: AbortSignal) => Promise<T>): { value?: T; error: string } {
  const { errorText } = useAccess();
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
  }, [key, errorText]);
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
