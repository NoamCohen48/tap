import type { KeyboardEvent } from "react";

/** Moves the focus along the rows of a list with the arrow keys. */
export function arrows(event: KeyboardEvent<HTMLElement>, rows: string): void {
  const step = event.key === "ArrowDown" ? 1 : event.key === "ArrowUp" ? -1 : 0;
  if (!step) return;
  const all = [...event.currentTarget.querySelectorAll<HTMLElement>(rows)];
  const at = all.indexOf(document.activeElement as HTMLElement);
  if (at < 0) return;
  event.preventDefault();
  const next = all[at + step];
  next?.focus();
  next?.click();
}
