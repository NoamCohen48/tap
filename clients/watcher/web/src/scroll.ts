// Scrolling one list. Element.scrollIntoView also scrolls everything around it, the page included.

/** Scrolls [box], and only it, until [element] shows; with "center", puts it in the middle. */
export function reveal(box: HTMLElement | null, element: Element | null | undefined, where: "nearest" | "center" = "nearest"): void {
  if (!box || !element) return;
  const outer = box.getBoundingClientRect();
  const inner = element.getBoundingClientRect();
  // A sticky heading covers the top of the list.
  const top = outer.top + (parseFloat(getComputedStyle(box).scrollPaddingTop) || 0);
  const shift = (start: number, end: number, from: number, to: number) => {
    if (where === "center") return (start + end) / 2 - (from + to) / 2;
    if (start < from) return start - from;
    // Taller than the box: its start matters more than its end.
    return end > to ? Math.min(end - to, start - from) : 0;
  };
  box.scrollTop += shift(inner.top, inner.bottom, top, outer.bottom);
  box.scrollLeft += shift(inner.left, inner.right, outer.left, outer.right);
}

/** Up, Down, Home and End move between the [selector] elements of a list that is one Tab stop. */
export function onListKey(event: { key: string; currentTarget: HTMLElement; target: EventTarget; ctrlKey: boolean; altKey: boolean; metaKey: boolean; preventDefault: () => void; stopPropagation: () => void }, selector: string, sideways = false): void {
  if (event.ctrlKey || event.altKey || event.metaKey) return;
  const items = [...event.currentTarget.querySelectorAll<HTMLElement>(selector)];
  const at = items.indexOf(event.target as HTMLElement);
  if (at < 0) return;
  const moves: Record<string, number> = { ArrowDown: at + 1, ArrowUp: at - 1, Home: 0, End: items.length - 1, ...(sideways && { ArrowRight: at + 1, ArrowLeft: at - 1 }) };
  const next = moves[event.key];
  if (next === undefined) return;
  event.preventDefault();
  event.stopPropagation();
  items[Math.max(0, Math.min(next, items.length - 1))].focus();
}
