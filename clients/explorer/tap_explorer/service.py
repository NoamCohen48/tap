"""The page's calls, relayed to the Tap daemon. The daemon's token stays in this process."""

from __future__ import annotations

import asyncio
import contextlib
from collections.abc import AsyncGenerator, AsyncIterator, Awaitable, Callable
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

SUFFIX = ".tapmap"
"""Of an exported map's file name."""


class Explorer:
    """Implements `tap.explorer.v1.ExplorerService`. The channel opens with the first call, so the
    daemon may start later, and again after a failure (a restarted daemon has a new port and token)."""

    def __init__(
        self,
        connection_id: str = "",
        package_name: str = "",
        endpoint: Endpoint | None = None,
        map_name: str = "",
    ) -> None:
        self._open_connection_id = connection_id
        self._open_package_name = package_name
        self._open_map_name = map_name
        self._endpoint = endpoint
        self._channel: grpc.aio.Channel | None = None
        self._opening = asyncio.Lock()
        self._metadata: tuple[tuple[str, str], ...] = ()

    async def list_sessions(
        self, request: pb.ListSessionsRequest, ctx: RequestContext | None = None
    ) -> pb.ListSessionsResponse:
        page = await self._call(
            lambda channel: history_pb2_grpc.HistoryServiceStub(channel).ReadHistory,
            history.ReadHistoryRequest(newest_first=True, limit=RECENT_CALLS),
        )
        return pb.ListSessionsResponse(
            sessions=sessions(page.entries),
            open_connection_id=self._open_connection_id,
            open_package_name=self._open_package_name,
            open_map_name=self._open_map_name,
        )

    async def get_map(
        self, request: app_map.GetMapRequest, ctx: RequestContext | None = None
    ) -> app_map.GetMapResponse:
        return await self._call(lambda channel: _maps(channel).GetMap, request)

    async def compare_maps(
        self, request: app_map.CompareMapsRequest, ctx: RequestContext | None = None
    ) -> app_map.CompareMapsResponse:
        return await self._call(lambda channel: _maps(channel).CompareMaps, request)

    async def list_maps(
        self, request: app_map.ListMapsRequest, ctx: RequestContext | None = None
    ) -> app_map.ListMapsResponse:
        return await self._call(lambda channel: _maps(channel).ListMaps, request)

    async def add_to_map(
        self, request: app_map.AddToMapRequest, ctx: RequestContext | None = None
    ) -> app_map.AddToMapResponse:
        return await self._call(lambda channel: _maps(channel).AddToMap, request)

    async def edit_map(
        self, request: app_map.EditMapRequest, ctx: RequestContext | None = None
    ) -> app_map.EditMapResponse:
        return await self._call(lambda channel: _maps(channel).EditMap, request)

    async def delete_map(
        self, request: app_map.DeleteMapRequest, ctx: RequestContext | None = None
    ) -> app_map.DeleteMapResponse:
        return await self._call(lambda channel: _maps(channel).DeleteMap, request)

    async def set_learning(
        self, request: app_map.SetLearningRequest, ctx: RequestContext | None = None
    ) -> app_map.SetLearningResponse:
        return await self._call(lambda channel: _maps(channel).SetLearning, request)

    async def list_learning(
        self, request: app_map.ListLearningRequest, ctx: RequestContext | None = None
    ) -> app_map.ListLearningResponse:
        return await self._call(lambda channel: _maps(channel).ListLearning, request)

    async def picture(self, evidence_id: str) -> bytes:
        """The JPEG kept with a step's screen; NOT_FOUND when it has none or is no longer kept."""
        found = await self._call(
            lambda channel: evidence_pb2_grpc.EvidenceServiceStub(channel).GetEvidence,
            evidence.GetEvidenceRequest(evidence_id=evidence_id),
        )
        if not found.jpeg:
            raise ConnectError(Code.NOT_FOUND, "no picture was kept with this screen")
        return found.jpeg

    async def saved_picture(self, map_name: str, evidence_id: str) -> bytes:
        """The JPEG a saved map keeps for a step."""
        found = await self._call(
            lambda channel: _maps(channel).GetMapPicture,
            app_map.GetMapPictureRequest(map_name=map_name, evidence_id=evidence_id),
        )
        return found.jpeg

    async def export_map(self, map_name: str) -> AsyncGenerator[bytes, None]:
        """The saved map as one file, in chunks."""
        async with self._connected() as channel:
            chunks = _maps(channel).ExportMap(
                app_map.ExportMapRequest(map_name=map_name), metadata=self._metadata
            )
            async for part in chunks:
                yield part.chunk

    async def import_map(
        self, map_name: str, chunks: AsyncIterator[bytes]
    ) -> app_map.SavedMap:
        """Saves an exported map under a name no map has."""

        async def parts() -> AsyncIterator[app_map.ImportMapRequest]:
            yield app_map.ImportMapRequest(map_name=map_name)
            async for chunk in chunks:
                yield app_map.ImportMapRequest(chunk=chunk)

        async with self._connected() as channel:
            saved = await _maps(channel).ImportMap(parts(), metadata=self._metadata)
            return saved.map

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
        async with self._connected() as channel:
            return await method(channel)(request, metadata=self._metadata, timeout=60)

    @contextlib.asynccontextmanager
    async def _connected(self) -> AsyncIterator[grpc.aio.Channel]:
        """The channel; a refused call is raised as the page's error, in the daemon's words."""
        channel = await self._open()
        try:
            yield channel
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


def _maps(channel: grpc.aio.Channel) -> app_map_pb2_grpc.AppMapServiceStub:
    return app_map_pb2_grpc.AppMapServiceStub(channel)


_CODES = {
    grpc.StatusCode.INVALID_ARGUMENT: Code.INVALID_ARGUMENT,
    grpc.StatusCode.NOT_FOUND: Code.NOT_FOUND,
    grpc.StatusCode.ALREADY_EXISTS: Code.ALREADY_EXISTS,
    grpc.StatusCode.FAILED_PRECONDITION: Code.FAILED_PRECONDITION,
    grpc.StatusCode.RESOURCE_EXHAUSTED: Code.RESOURCE_EXHAUSTED,
    grpc.StatusCode.UNAUTHENTICATED: Code.UNAUTHENTICATED,
    grpc.StatusCode.UNIMPLEMENTED: Code.UNIMPLEMENTED,
}
