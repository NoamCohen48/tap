// People's words for what moved the app: "Tap “Pay”", "Launch", "Press Back".

import { type MapAction, type MapState, type MapStateCause, type UnopenedControl, UnopenedReason } from "./gen/app_map_pb";

const WORDS: Record<string, string> = {
  press_key: "Press",
  set_text: "Type in",
  type_text: "Type",
  clear_text: "Clear",
  launch: "Launch",
  cold_launch: "Launch",
  open_link: "Open a link",
  start_intent_activity: "Open with an intent",
  perform_ime_action: "Keyboard action in",
  hide_keyboard: "Hide the keyboard",
};

export function action(value: MapAction | undefined): string {
  if (!value) return "By itself";
  const verb = WORDS[value.operation] ?? sentence(value.operation);
  if (value.operation === "launch" || value.operation === "cold_launch" || value.operation === "open_link") return verb;
  if (!value.target) return verb;
  return value.operation === "press_key" ? `${verb} ${value.target.replace(/^key=/, "")}` : `${verb} “${value.target}”`;
}

const MAX_SIGNS = 3;

/** What a state shows: "Says “Wrong password”, “Save” is disabled". */
export function shows(state: MapState): string {
  const signs = state.signs.map((sign) => sign.summary);
  const more = signs.length - MAX_SIGNS;
  const said = signs.slice(0, MAX_SIGNS).join(", ") + (more > 0 ? ` and ${more} more` : "");
  return said.charAt(0).toUpperCase() + said.slice(1);
}

/** What led to a state of `screenId`: "Tap “Log in” with a value in “Password”". */
export function after(cause: MapStateCause, screenId: string, names: Map<string, string>): string {
  const filled = cause.filled.length ? ` with a value in ${cause.filled.map((field) => `“${field}”`).join(", ")}` : "";
  const elsewhere = cause.fromScreenId && cause.fromScreenId !== screenId ? ` on ${names.get(cause.fromScreenId) ?? "another screen"}` : "";
  return action(cause.action) + filled + elsewhere;
}

function sentence(operation: string): string {
  const words = operation.replaceAll("_", " ");
  return words.charAt(0).toUpperCase() + words.slice(1);
}

const REASONS: Record<UnopenedReason, string> = {
  [UnopenedReason.UNSPECIFIED]: "",
  [UnopenedReason.HELD]: "Left alone",
  [UnopenedReason.NEEDS_INPUT]: "Needs a value from you",
  [UnopenedReason.NO_SELECTOR]: "Only its position tells it from others",
  [UnopenedReason.FAILED]: "Did not open",
  [UnopenedReason.NOT_REACHED]: "The crawl ended first",
  [UnopenedReason.ALIKE]: "Not tried, others like it brought nothing new",
};

/** Why a crawler did not open something. */
export const whyNot = (value: Pick<UnopenedControl, "reason" | "detail">) => [REASONS[value.reason], value.detail].filter(Boolean).join(": ");

export function times(count: number): string {
  return count === 1 ? "once" : count === 2 ? "twice" : `${count} times`;
}

export function when(ms: number, now = Date.now()): string {
  const date = new Date(ms);
  const time = date.toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" });
  if (new Date(now).toDateString() === date.toDateString()) return `today ${time}`;
  return `${date.toLocaleDateString([], { day: "numeric", month: "short" })} ${time}`;
}

export const amount = (count: number, one: string, many = `${one}s`) => `${count} ${count === 1 ? one : many}`;
