"""A Tap server in memory: history, one map and one picture."""

from __future__ import annotations

from collections.abc import Iterator
from concurrent import futures

import grpc
import pytest
from tap_e2e.client import Endpoint
from tap_e2e.proto import (
    app_map_pb2,
    app_map_pb2_grpc,
    evidence_pb2,
    evidence_pb2_grpc,
    history_pb2,
    history_pb2_grpc,
)

TOKEN = "daemon-token"


class FakeTap(
    history_pb2_grpc.HistoryServiceServicer,
    app_map_pb2_grpc.AppMapServiceServicer,
    evidence_pb2_grpc.EvidenceServiceServicer,
):
    """Answers with what a test puts in it and remembers the requests."""

    def __init__(self) -> None:
        self.entries: list[history_pb2.HistoryEntry] = []
        self.requests: list[object] = []
        self.pictures = {"e1": b"jpeg", "secure": b""}

    def _check(self, request: object, context: grpc.ServicerContext) -> None:
        self.requests.append(request)
        if ("authorization", f"Bearer {TOKEN}") not in context.invocation_metadata():
            context.abort(grpc.StatusCode.UNAUTHENTICATED, "wrong token")

    def ReadHistory(self, request, context):
        self._check(request, context)
        return history_pb2.ReadHistoryResponse(entries=self.entries)

    def GetMap(self, request, context):
        self._check(request, context)
        if not request.selection.connection_ids:
            context.abort(grpc.StatusCode.INVALID_ARGUMENT, "select a connection")
        return app_map_pb2.GetMapResponse(
            map=app_map_pb2.AppMap(package_name="com.example.shop")
        )

    def GetEvidence(self, request, context):
        self._check(request, context)
        if request.evidence_id not in self.pictures:
            context.abort(grpc.StatusCode.NOT_FOUND, "UNKNOWN_EVIDENCE")
        return evidence_pb2.GetEvidenceResponse(jpeg=self.pictures[request.evidence_id])


@pytest.fixture
def tap() -> Iterator[tuple[FakeTap, Endpoint]]:
    """The fake server and where it listens."""
    fake = FakeTap()
    server = grpc.server(futures.ThreadPoolExecutor(max_workers=2))
    history_pb2_grpc.add_HistoryServiceServicer_to_server(fake, server)
    app_map_pb2_grpc.add_AppMapServiceServicer_to_server(fake, server)
    evidence_pb2_grpc.add_EvidenceServiceServicer_to_server(fake, server)
    port = server.add_insecure_port("127.0.0.1:0")
    server.start()
    try:
        yield fake, Endpoint(f"127.0.0.1:{port}", TOKEN)
    finally:
        server.stop(0)
