export type View = "live" | "library";

/** What a location hash names: `#/live/<serial>` or `#/library`; anything else is Live. */
export function parseHash(hash: string): { view: View; serial: string } {
  const [view, serial = ""] = hash.replace(/^#\/?/, "").split("/");
  let decoded = "";
  try {
    decoded = decodeURIComponent(serial);
  } catch {
    // A malformed escape (a hand-edited link) names no device.
  }
  return { view: view === "library" ? "library" : "live", serial: decoded };
}
