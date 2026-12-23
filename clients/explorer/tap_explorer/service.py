"""The page's read-only calls, relayed to the Tap daemon. The daemon's token stays in this process."""

from __future__ import annotations

import asyncio
from collections.abc import Awaitable, Callable
from typing import Any

import grpc
from connectrpc.code import Code
from connectrpc.errors import ConnectError
from connectrpc.request import RequestContext
from tap_e2e.client import Endpoint, resolve_endpoint
from tap_e2e.proto import app_map_pb2 as app_map
from tap_e2e.proto import app_map_pb2_grpc, evidence_pb2_grpc, history_pb2_grpc
from tap_e2e.proto import evidence_pb2 as evidence
from tap_e2e.proto import history_pb2 as history

from ._gen import explorer_pb2 as pb

RECENT_CALLS = 5000
"""Sessions are found among this many of the newest calls: the most one history page holds."""


class Explorer:
    """Implements `tap.explorer.v1.ExplorerService`. The channel opens with the first call, so the
    daemon may start later, and again after a failure (a restarted daemon has a new port and token)."""

    def __init__(
        self,
        connection_id: str = "",
        package_name: str = "",
        endpoint: Endpoint | None = None,
    ) -> None:
        self._open_connection_id = connection_id
        self._open_package_name = package_name
        self._endpoint = endpoint
        self._channel: grpc.aio.Channel | None = None
        self._opening = asyncio.Lock()
        self._metadata: tuple[tuple[str, str], ...] = ()

    async def list_sessions(
        self, request: pb.ListSessionsRequest, ctx: RequestContext
    ) -> pb.ListSessionsResponse:
        page = await self._call(
            lambda channel: history_pb2_grpc.HistoryServiceStub(channel).ReadHistory,
            history.ReadHistoryRequest(newest_first=True, limit=RECENT_CALLS),
        )
        return pb.ListSessionsResponse(
            sessions=sessions(page.entries),
            open_connection_id=self._open_connection_id,
            open_package_name=self._open_package_name,
        )

    async def get_map(
        self, request: app_map.GetMapRequest, ctx: RequestContext
    ) -> app_map.GetMapResponse:
        return await self._call(
            lambda channel: app_map_pb2_grpc.AppMapServiceStub(channel).GetMap, request
        )

    async def picture(self, evidence_id: str) -> bytes:
        """The JPEG kept with a step's screen; NOT_FOUND when it has none or is no longer kept."""
        found = await self._call(
            lambda channel: evidence_pb2_grpc.EvidenceServiceStub(channel).GetEvidence,
            evidence.GetEvidenceRequest(evidence_id=evidence_id),
        )
        if not found.jpeg:
            raise ConnectError(Code.NOT_FOUND, "no picture was kept with this screen")
        return found.jpeg

    async def close(self) -> None:
        async with self._opening:
            if self._channel is not None:
                await self._channel.close()
                self._channel = None

    async def _call(
        self,
        method: Callable[[grpc.aio.Channel], Callable[..., Awaitable[Any]]],
        request: Any,
    ) -> Any:
        channel = await self._open()
        try:
            return await method(channel)(request, metadata=self._metadata, timeout=60)
        except grpc.aio.AioRpcError as error:
            if error.code() in (
                grpc.StatusCode.UNAVAILABLE,
                grpc.StatusCode.UNAUTHENTICATED,
            ):
                await self.close()
            raise ConnectError(
                _CODES.get(error.code(), Code.UNAVAILABLE),
                error.details() or "the Tap server refused the request",
            ) from error

    async def _open(self) -> grpc.aio.Channel:
        async with self._opening:
            if self._channel is None:
                try:
                    endpoint = self._endpoint or await asyncio.to_thread(
                        resolve_endpoint
                    )
                except Exception as error:
                    raise ConnectError(
                        Code.UNAVAILABLE, f"Tap server not found: {error}"
                    ) from error
                if endpoint.token:
                    self._metadata = (("authorization", f"Bearer {endpoint.token}"),)
                self._channel = grpc.aio.insecure_channel(
                    endpoint.address,
                    options=[("grpc.max_receive_message_length", 64 * 1024 * 1024)],
                )
            return self._channel


def sessions(newest_first: list[history.HistoryEntry]) -> list[pb.Session]:
    """One session per connection, in the order of their newest calls."""
    found: dict[str, pb.Session] = {}
    for entry in newest_first:
        if not entry.HasField("call"):
            continue
        session = found.setdefault(
            entry.source_id,
            pb.Session(
                connection_id=entry.source_id, last_call_at_ms=entry.received_at_ms
            ),
        )
        call = entry.call
        if call.serial and call.serial not in session.serials:
            session.serials.append(call.serial)
        if call.HasField("app") and call.app.operation in ("launch", "cold_launch"):
            if call.app.package_name not in session.packages:
                session.packages.append(call.app.package_name)
    return list(found.values())


_CODES = {
    grpc.StatusCode.INVALID_ARGUMENT: Code.INVALID_ARGUMENT,
    grpc.StatusCode.NOT_FOUND: Code.NOT_FOUND,
    grpc.StatusCode.UNAUTHENTICATED: Code.UNAUTHENTICATED,
    grpc.StatusCode.UNIMPLEMENTED: Code.UNIMPLEMENTED,
}
