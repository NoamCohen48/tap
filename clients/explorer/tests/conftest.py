"""A Tap server in memory: history, one map, one picture and saved maps by name."""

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
        self.files: dict[str, bytes] = {}
        self.comparison = app_map_pb2.CompareMapsResponse()
        self.learned: dict[str, app_map_pb2.LearnedApp] = {}

    def _check(self, request: object, context: grpc.ServicerContext) -> None:
        self.requests.append(request)
        if ("authorization", f"Bearer {TOKEN}") not in context.invocation_metadata():
            context.abort(grpc.StatusCode.UNAUTHENTICATED, "wrong token")

    def ReadHistory(self, request, context):
        self._check(request, context)
        return history_pb2.ReadHistoryResponse(entries=self.entries)

    def GetMap(self, request, context):
        self._check(request, context)
        if request.map_name:
            self._saved(request.map_name, context)
        elif not request.selection.connection_ids:
            context.abort(grpc.StatusCode.INVALID_ARGUMENT, "select a connection")
        return app_map_pb2.GetMapResponse(
            map=app_map_pb2.AppMap(package_name="com.example.shop")
        )

    def CompareMaps(self, request, context):
        self._check(request, context)
        for side in (request.before, request.after):
            if side.map_name:
                self._saved(side.map_name, context)
        return self.comparison

    def _saved(self, name: str, context: grpc.ServicerContext) -> bytes:
        if name not in self.files:
            context.abort(grpc.StatusCode.NOT_FOUND, f"no map is named {name}")
        return self.files[name]

    def ListMaps(self, request, context):
        self._check(request, context)
        return app_map_pb2.ListMapsResponse(
            maps=[app_map_pb2.SavedMap(name=name) for name in sorted(self.files)]
        )

    def AddToMap(self, request, context):
        self._check(request, context)
        self.files.setdefault(request.map_name, b"one map")
        saved = app_map_pb2.SavedMap(
            name=request.map_name,
            package_name="com.example.shop",
            lanes=2,
            visits=31,
            retained_bytes=2_340_000,
        )
        return app_map_pb2.AddToMapResponse(map=saved, added_visits=30)

    def EditMap(self, request, context):
        self._check(request, context)
        self._saved(request.map_name, context)
        return app_map_pb2.EditMapResponse(
            map=app_map_pb2.AppMap(name=request.map_name)
        )

    def DeleteMap(self, request, context):
        self._check(request, context)
        self._saved(request.map_name, context)
        del self.files[request.map_name]
        return app_map_pb2.DeleteMapResponse()

    def SetLearning(self, request, context):
        self._check(request, context)
        if not request.on:
            self.learned.pop(request.package_name, None)
            return app_map_pb2.SetLearningResponse()
        app = app_map_pb2.LearnedApp(
            package_name=request.package_name,
            map_name=request.map_name or request.package_name,
            pictures=request.pictures,
        )
        self.learned[app.package_name] = app
        return app_map_pb2.SetLearningResponse(app=app)

    def ListLearning(self, request, context):
        self._check(request, context)
        return app_map_pb2.ListLearningResponse(apps=self.learned.values())

    def GetMapPicture(self, request, context):
        self._check(request, context)
        self._saved(request.map_name, context)
        return app_map_pb2.GetMapPictureResponse(jpeg=b"saved jpeg")

    def ExportMap(self, request, context):
        self._check(request, context)
        data = self._saved(request.map_name, context)
        for start in range(0, len(data), 4):
            yield app_map_pb2.ExportMapResponse(chunk=data[start : start + 4])

    def ImportMap(self, request_iterator, context):
        first = next(request_iterator)
        self._check(first, context)
        if first.map_name in self.files:
            context.abort(
                grpc.StatusCode.ALREADY_EXISTS, f"a map is named {first.map_name}"
            )
        self.files[first.map_name] = b"".join(part.chunk for part in request_iterator)
        return app_map_pb2.ImportMapResponse(
            map=app_map_pb2.SavedMap(name=first.map_name)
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
