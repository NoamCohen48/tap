"""The page's Connect service (`tap.test.v1.TestUiService`) over a ``Project``."""

from __future__ import annotations

import asyncio
import contextlib
from collections.abc import AsyncGenerator, Iterator

from connectrpc.code import Code
from connectrpc.errors import ConnectError
from connectrpc.request import RequestContext
from tap_e2e.proto import command_pb2 as command
from tap_e2e.proto import device_log_pb2 as device_log
from tap_e2e.proto import evidence_pb2 as evidence
from tap_e2e.proto import history_pb2 as history

from ._gen import test_ui_pb2 as pb
from .daemon import DaemonError
from .project import Project, Refused, Unknown

LOG_ROWS = 5_000


@contextlib.contextmanager
def _answers() -> Iterator[None]:
    try:
        yield
    except Refused as error:
        raise ConnectError(Code.FAILED_PRECONDITION, str(error)) from error
    except Unknown as error:
        raise ConnectError(Code.NOT_FOUND, str(error)) from error
    except ValueError as error:
        raise ConnectError(Code.INVALID_ARGUMENT, str(error)) from error
    except DaemonError as error:
        raise ConnectError(Code.NOT_FOUND if error.not_found else Code.UNAVAILABLE, str(error)) from error


class Service:
    def __init__(self, project: Project) -> None:
        self.project = project

    async def watch(self, request: pb.WatchRequest, ctx: RequestContext) -> AsyncGenerator[pb.State, None]:
        sent = b""
        async for _ in self.project.changing.versions():
            state = self.project.state()
            data = state.SerializeToString(deterministic=True)
            if data != sent:
                sent = data
                yield state

    async def watch_attempt(
        self, request: pb.WatchAttemptRequest, ctx: RequestContext
    ) -> AsyncGenerator[pb.Attempt, None]:
        sent = b""
        async for _ in self.project.changing.versions():
            attempt = self.project.attempt(request.test_id)
            data = attempt.SerializeToString(deterministic=True)
            if data != sent:
                sent = data
                yield attempt

    async def run(self, request: pb.RunRequest, ctx: RequestContext) -> pb.RunResponse:
        with _answers():
            self.project.run(request.test_ids)
        return pb.RunResponse()

    async def stop(self, request: pb.StopRequest, ctx: RequestContext) -> pb.StopResponse:
        self.project.stop()
        return pb.StopResponse()

    async def set_run_on_change(
        self, request: pb.SetRunOnChangeRequest, ctx: RequestContext
    ) -> pb.SetRunOnChangeResponse:
        with _answers():
            self.project.set_on_change(request.test_id, request.on)
        return pb.SetRunOnChangeResponse()

    async def set_apps(self, request: pb.SetAppsRequest, ctx: RequestContext) -> pb.SetAppsResponse:
        with _answers():
            self.project.set_apps(request.apps)
        return pb.SetAppsResponse()

    async def refresh(self, request: pb.RefreshRequest, ctx: RequestContext) -> pb.RefreshResponse:
        with _answers():
            self.project.refresh()
        return pb.RefreshResponse()

    async def get_source(self, request: pb.GetSourceRequest, ctx: RequestContext) -> pb.GetSourceResponse:
        with _answers():
            return await asyncio.to_thread(self.project.source, request.test_id, request.file)

    async def get_screen(self, request: pb.GetScreenRequest, ctx: RequestContext) -> evidence.GetEvidenceResponse:
        screen = self.project.store.screen(request.evidence_id)
        if screen is None:
            raise ConnectError(Code.NOT_FOUND, "This screen is no longer kept")
        return screen

    async def get_output(self, request: pb.GetOutputRequest, ctx: RequestContext) -> pb.GetOutputResponse:
        return pb.GetOutputResponse(text=self.project.output.text(), cut=self.project.output.cut)

    async def get_log(self, request: pb.GetLogRequest, ctx: RequestContext) -> pb.GetLogResponse:
        attempt = self.project.attempts.get(request.test_id)
        if attempt is None or not attempt.connection_id:
            return pb.GetLogResponse()
        ask = history.ReadHistoryRequest(
            selection=history.HistorySelection(connection_ids=[attempt.connection_id], serials=attempt.serials),
            include_logs=True,
            log_filter=history.HistoryLogFilter(
                packages=self.project.apps if request.only_apps else [], exclude_actions=True
            ),
            from_time_ms=request.from_epoch_ms or attempt.started_ms,
            limit=LOG_ROWS,
        )
        until = request.until_epoch_ms or (0 if attempt.running else attempt.finished_ms)
        if until:
            ask.until_time_ms = until
        response = pb.GetLogResponse()
        with _answers():
            while True:
                page = await self.project.daemon.history(ask)
                serials = {source.id: source.device_log.serial for source in page.sources}
                for entry in page.entries:
                    row = _row(entry, serials.get(entry.source_id, ""))
                    if row is not None:
                        response.rows.append(row)
                response.issues.extend(i.message for i in page.issues if i.message not in response.issues)
                if not page.page.next_cursor or len(response.rows) >= LOG_ROWS:
                    response.cut = bool(page.page.next_cursor)
                    return response
                ask = history.ReadHistoryRequest(cursor=page.page.next_cursor, limit=LOG_ROWS)


def _row(entry: history.HistoryEntry, serial: str) -> pb.LogRow | None:
    row = pb.LogRow(at_epoch_ms=entry.received_at_ms, serial=serial)
    kind = entry.WhichOneof("kind")
    if kind == "line":
        name = device_log.LogPriority.Name(entry.line.priority).removeprefix("LOG_PRIORITY_")
        row.priority = "" if name == "UNSPECIFIED" else name[0]
        row.tag, row.message = entry.line.tag, entry.line.message
        row.packages.extend(entry.line.packages)
    elif kind == "marker":
        row.message = f"— {entry.marker} —"
    elif kind == "gap":
        row.message = f"Lines may be missing here: {entry.gap}"
    elif kind == "death":
        death = entry.death.death
        row.serial, row.priority, row.tag = entry.death.serial, "F", death.process_name
        what = "stopped answering" if death.kind == command.AppDeath.KIND_ANR else "crashed"
        row.message = f"{death.package_name} {what}: {death.stack_trace or f'{death.exception_class} {death.message}'.strip()}"
        row.packages.append(death.package_name)
    else:
        return None
    return row
