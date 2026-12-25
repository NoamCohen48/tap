// The page's one client: the tap-test back end on the page's own origin (same-origin cookie).

import { Code, ConnectError, createClient } from "@connectrpc/connect";
import { createConnectTransport } from "@connectrpc/connect-web";
import { TestUiService } from "./gen/test_ui_pb";

export const api = createClient(TestUiService, createConnectTransport({ baseUrl: window.location.origin, useBinaryFormat: true }));

export function errorText(error: unknown): string {
  if (error instanceof ConnectError) return error.rawMessage || Code[error.code];
  return error instanceof Error ? error.message : "Request failed";
}

/** The page has no login cookie, or one of an earlier launch. */
export function denied(error: unknown): boolean {
  return error instanceof ConnectError && error.code === Code.Unauthenticated;
}
