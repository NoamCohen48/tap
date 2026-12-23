import type { KeyboardEvent } from "react";

/** Arrow keys, Home and End move between the tabs of a `tablist`, opening the one they reach. */
export function onTabListKey(event: KeyboardEvent<HTMLElement>): void {
  const tabs = [...event.currentTarget.querySelectorAll<HTMLButtonElement>('[role="tab"]:not(:disabled)')];
  const at = tabs.indexOf(event.target as HTMLButtonElement);
  if (at < 0 || event.ctrlKey || event.altKey || event.metaKey) return;
  const next = { ArrowRight: at + 1, ArrowLeft: at - 1 + tabs.length, Home: 0, End: tabs.length - 1 }[event.key];
  if (next === undefined) return;
  event.preventDefault();
  event.stopPropagation();
  const tab = tabs[next % tabs.length]!;
  tab.focus();
  tab.click();
}
