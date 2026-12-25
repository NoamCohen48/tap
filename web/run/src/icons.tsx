// Inline SVG icons (no icon font: the page works offline). Decorative: the buttons carry text or
// an aria-label.

const stroke = { fill: "none", stroke: "currentColor", strokeWidth: 2, strokeLinecap: "round", strokeLinejoin: "round" } as const;

export const Logo = () => (
  <svg viewBox="0 0 64 64" aria-hidden="true">
    <rect x="15" y="5" width="34" height="54" rx="8" fill="none" stroke="currentColor" strokeWidth="4" />
    <path d="M23 31l7 8 12-16" fill="none" stroke="#FF6A3D" strokeWidth="5" strokeLinecap="round" strokeLinejoin="round" />
  </svg>
);

export const Play = () => (
  <svg viewBox="0 0 24 24" aria-hidden="true" {...stroke}>
    <path d="M7 5v14l11-7z" fill="currentColor" />
  </svg>
);

export const Stop = () => (
  <svg viewBox="0 0 24 24" aria-hidden="true">
    <rect x="7" y="7" width="10" height="10" rx="1.5" fill="currentColor" />
  </svg>
);

export const Search = () => (
  <svg viewBox="0 0 24 24" aria-hidden="true" {...stroke}>
    <circle cx="11" cy="11" r="7" />
    <path d="M20 20l-3.5-3.5" />
  </svg>
);

export const Close = () => (
  <svg viewBox="0 0 24 24" aria-hidden="true" {...stroke}>
    <path d="M6 6l12 12M18 6L6 18" />
  </svg>
);

export const Alert = () => (
  <svg viewBox="0 0 24 24" aria-hidden="true" {...stroke}>
    <circle cx="12" cy="12" r="9" />
    <path d="M12 7v6M12 16.5v.5" />
  </svg>
);

export const Check = () => (
  <svg viewBox="0 0 24 24" aria-hidden="true" {...stroke}>
    <path d="M5 12.5l4.5 4.5L19 7.5" />
  </svg>
);

export const Copy = () => (
  <svg viewBox="0 0 24 24" aria-hidden="true" {...stroke}>
    <rect x="9" y="9" width="11" height="11" rx="2" />
    <path d="M5 15H4V4h11v1" />
  </svg>
);

export const Save = () => (
  <svg viewBox="0 0 24 24" aria-hidden="true" {...stroke}>
    <path d="M12 4v11M7.5 11l4.5 4.5 4.5-4.5M5 20h14" />
  </svg>
);

export const Refresh = () => (
  <svg viewBox="0 0 24 24" aria-hidden="true" {...stroke}>
    <path d="M20 11a8 8 0 1 0-2 6M20 5v6h-6" />
  </svg>
);

/** Runs again when a file changes. */
export const Eye = () => (
  <svg viewBox="0 0 24 24" aria-hidden="true" {...stroke}>
    <path d="M2.5 12S6 5.5 12 5.5 21.5 12 21.5 12 18 18.5 12 18.5 2.5 12 2.5 12z" />
    <circle cx="12" cy="12" r="2.5" />
  </svg>
);

/** A test's state as a shape too, not only a colour. */
export const Mark = ({ mark }: { mark: string }) => (
  <svg viewBox="0 0 24 24" className={`mark ${mark}`} aria-hidden="true" {...stroke} strokeWidth={2.5}>
    {mark === "passed" && <path d="M5 12.5l4.5 4.5L19 7.5" />}
    {mark === "failed" && <path d="M6 6l12 12M18 6L6 18" />}
    {mark === "incomplete" && <path d="M12 5v9M12 18.5v.5" />}
    {mark === "skipped" && <path d="M6 12h12" />}
    {mark === "none" && <circle cx="12" cy="12" r="5" strokeWidth={2} />}
    {mark === "queued" && <circle cx="12" cy="12" r="5" strokeWidth={2} strokeDasharray="3 4" />}
    {mark === "running" && <path d="M12 4a8 8 0 1 1-8 8" />}
  </svg>
);
