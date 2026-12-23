// People's words for what moved the app: "Tap “Pay”", "Launch", "Press Back".

import type { MapAction } from "./gen/app_map_pb";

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

function sentence(operation: string): string {
  const words = operation.replaceAll("_", " ");
  return words.charAt(0).toUpperCase() + words.slice(1);
}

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
