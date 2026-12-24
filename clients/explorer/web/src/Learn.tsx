import { useState } from "react";
import { amount, when } from "./describe";
import type { LearnedApp } from "./gen/app_map_pb";

/** How an app is learned, as `SetLearning` takes it. */
export type Learning = { pictures: boolean };

/** Asks how, then has every session that uses the map's app add to the map. */
export function Learn({ onStart }: { onStart: (how: Learning) => Promise<boolean> }) {
  const [how, setHow] = useState<Learning>();
  const [busy, setBusy] = useState(false);
  if (!how) return <button type="button" onClick={() => setHow({ pictures: true })}>Keep learning…</button>;
  return (
    <form
      className="save"
      aria-label="Add every session that uses this app to the map"
      onSubmit={async (event) => {
        event.preventDefault();
        setBusy(true);
        if (await onStart(how)) setHow(undefined);
        setBusy(false);
      }}
    >
      <span>Add every session that uses this app:</span>
      <label className="check" title="Pictures are not redacted: from a phone in real use they show personal data">
        <input type="checkbox" checked={how.pictures} onChange={(event) => setHow({ pictures: event.target.checked })} />
        with pictures
      </label>
      <button type="submit" disabled={busy}>{busy ? "Starting…" : "Start"}</button>
      <button type="button" className="quiet" onClick={() => setHow(undefined)}>Cancel</button>
    </form>
  );
}

/** That the map is learning, how, and how to stop it. */
export function Learned({ app, onStop }: { app: LearnedApp; onStop: () => void }) {
  return (
    <p className={`strip learned${app.stopped ? "" : " strip-plain"}`} role="status">
      <span>
        {app.stopped ? <><strong>Not learning now:</strong> {app.stopped}. </> : <><strong>Learning.</strong> Every session that uses {app.packageName} adds to this map. </>}
        {learnedFrom(app)}
      </span>
      <button type="button" className="link" onClick={onStop}>Stop learning</button>
    </p>
  );
}

/** "With pictures. 120 steps, the last today 10:20." */
export function learnedFrom(app: Pick<LearnedApp, "pictures" | "visits" | "lastAddedAtMs">): string {
  const last = app.lastAddedAtMs === undefined ? "Nothing was added yet." : `${amount(app.visits, "step")}, the last ${when(Number(app.lastAddedAtMs))}.`;
  return `${app.pictures ? "With" : "Without"} pictures. ${last}`;
}
