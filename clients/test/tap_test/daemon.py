"""The back end's channel to the Tap daemon: what the project's tests did, never a call of its own.

Only `Info`, `Watch`, `GetEvidence`, `ReadHistory` and `SaveTest`: nothing here connects, attaches, executes or
renews a connection. The token stays in this process.
"""

from __future__ import annotations

import asyncio
from collections.abc import AsyncGenerator, Awaitable, Callable

import grpc
from tap_e2e.client import Endpoint, resolve_endpoint
from tap_e2e.proto import client_connection_pb2 as connection
from tap_e2e.proto import client_connection_pb2_grpc, evidence_pb2_grpc, history_pb2_grpc, test_pb2_grpc, watch_pb2_grpc
from tap_e2e.proto import evidence_pb2 as evidence
from tap_e2e.proto import history_pb2 as history
from tap_e2e.proto import test_pb2 as test
from tap_e2e.proto import watch_pb2 as watch


class DaemonError(Exception):
    """A call that failed, in words; ``not_found`` for what the daemon no longer has."""

    def __init__(self, message: str, not_found: bool = False) -> None:
        super().__init__(message)
        self.not_found = not_found


def _error(error: grpc.aio.AioRpcError) -> DaemonError:
    return DaemonError(error.details() or error.code().name, error.code() is grpc.StatusCode.NOT_FOUND)


class Daemon:
    """Opens at the first call (the daemon may start later) and again after ``reset``."""

    def __init__(self, endpoint: Endpoint | None = None) -> None:
        self._endpoint = endpoint
        self._channel: grpc.aio.Channel | None = None
        self._metadata: tuple[tuple[str, str], ...] = ()
        self._opening = asyncio.Lock()

    async def _open(self) -> grpc.aio.Channel:
        async with self._opening:
            if self._channel is None:
                try:
                    endpoint = self._endpoint or await asyncio.to_thread(resolve_endpoint)
                except Exception as error:
                    raise DaemonError(str(error)) from error
                self._metadata = (("authorization", f"Bearer {endpoint.token}"),) if endpoint.token else ()
                self._channel = grpc.aio.insecure_channel(
                    endpoint.address, options=[("grpc.max_receive_message_length", 64 * 1024 * 1024)]
                )
            return self._channel

    async def reset(self) -> None:
        """The next call looks for the daemon again: a restarted one has a new port and token."""
        async with self._opening:
            if self._channel is not None:
                await self._channel.close()
                self._channel = None

    close = reset

    async def _call(self, call: Callable[[grpc.aio.Channel], Awaitable]):
        channel = await self._open()
        try:
            return await call(channel)
        except grpc.aio.AioRpcError as error:
            raise _error(error) from error

    async def info(self) -> connection.InfoResponse:
        return await self._call(
            lambda channel: client_connection_pb2_grpc.ClientConnectionServiceStub(channel).Info(
                connection.InfoRequest(), metadata=self._metadata, timeout=5
            )
        )

    async def evidence(self, evidence_id: str) -> evidence.GetEvidenceResponse:
        """A screen the driver already read; waits for one it is reading."""
        return await self._call(
            lambda channel: evidence_pb2_grpc.EvidenceServiceStub(channel).GetEvidence(
                evidence.GetEvidenceRequest(evidence_id=evidence_id), metadata=self._metadata, timeout=30
            )
        )

    async def history(self, request: history.ReadHistoryRequest) -> history.ReadHistoryResponse:
        return await self._call(
            lambda channel: history_pb2_grpc.HistoryServiceStub(channel).ReadHistory(
                request, metadata=self._metadata, timeout=30
            )
        )

    async def save_test(self, request: test.SaveTestRequest) -> bytes:
        """One HTML file that shows the run without Tap."""
        async def read(channel: grpc.aio.Channel) -> bytes:
            call = test_pb2_grpc.TestServiceStub(channel).SaveTest(request, metadata=self._metadata, timeout=60)
            return b"".join([part.html async for part in call])

        return await self._call(read)

    async def watch(self, after_seq: int) -> AsyncGenerator[watch.WatchResponse, None]:
        channel = await self._open()
        call = watch_pb2_grpc.WatchServiceStub(channel).Watch(
            watch.WatchRequest(after_seq=after_seq), metadata=self._metadata
        )
        try:
            async for response in call:
                yield response
        except grpc.aio.AioRpcError as error:
            raise _error(error) from error
        finally:
            call.cancel()
