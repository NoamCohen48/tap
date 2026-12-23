// The page's one client: the back end on the page's own origin (same-origin cookie).

import { Code, ConnectError, createClient } from "@connectrpc/connect";
import { createConnectTransport } from "@connectrpc/connect-web";
import { ExplorerService } from "./gen/explorer_pb";

export const api = createClient(ExplorerService, createConnectTransport({ baseUrl: window.location.origin }));

export function errorText(error: unknown): string {
  if (error instanceof ConnectError) {
    if (error.code === Code.Unauthenticated) return "Open the link tap-explorer printed: this tab is not signed in.";
    if (error.code === Code.Unimplemented) return "This Tap server is too old to draw maps. Update it and restart it.";
    return error.rawMessage || Code[error.code];
  }
  return error instanceof Error ? error.message : "Request failed";
}

/** A step's picture: from the history, or from the saved map of that name. */
export const pictureUrl = (mapName: string, evidenceId?: string) =>
  evidenceId && `${mapName ? `/maps/${encodeURIComponent(mapName)}` : ""}/pictures/${encodeURIComponent(evidenceId)}`;
export const fileUrl = (mapName: string) => `/maps/${encodeURIComponent(mapName)}/file`;
