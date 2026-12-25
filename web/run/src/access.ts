// Where the view gets what is too large to hand it at once: the back end of `tap-test ui`, or the saved file.

import { createContext, useContext } from "react";
import type { EvidenceScreen } from "@gen/evidence_pb";
import type { LogRow } from "./run";

/** A part of a source file, from line `firstLine` on. */
export type Excerpt = { firstLine: number; text: string };
export type Source = { parts: Excerpt[]; /** The file has changed since the test ran. */ changed: boolean };
export type Log = { rows: LogRow[]; /** What is missing, in words. */ issues: string[]; /** There were more; these are the first. */ cut: boolean };

/** Milliseconds since 1970; 0: from the start of the run, or to its end. */
export type Span = { from: bigint; until: bigint };

export type Access = {
  /** The address of a kept screen's picture. */
  picture: (evidenceId: string) => string;
  /** A kept screen's elements; undefined when they were not kept. */
  screen: (evidenceId: string, signal?: AbortSignal) => Promise<EvidenceScreen | undefined>;
  /** A source file as it was when the test ran. */
  source: (file: string, signal: AbortSignal) => Promise<Source>;
  log: (span: Span, onlyApps: boolean, signal: AbortSignal) => Promise<Log>;
  errorText: (error: unknown) => string;
};

export const AccessContext = createContext<Access | undefined>(undefined);

export function useAccess(): Access {
  const access = useContext(AccessContext);
  if (!access) throw new Error("no AccessContext around the view");
  return access;
}
