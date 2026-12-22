"""Server-side analysis of system traces, app CPU profiles and heap dumps (``TapConnection.analysis``).

The file is uploaded to the Tap server, so the server may run elsewhere; no device is involved.
Traces are read by Perfetto's Trace Processor, which the server runs from
``tap start --trace-processor PATH`` (or ``trace_processor_shell`` on its ``PATH``), simpleperf
profiles by the Android NDK's simpleperf (``tap start --simpleperf PATH``). Heap dumps are searched
for leaks with Shark, LeakCanary's heap analysis library, which the server includes.
Tap returns numbers and leak traces; what counts as too slow or a leak worth failing on is the
test's decision.
"""
from __future__ import annotations

import enum
import os
from collections.abc import Iterator, Sequence
from dataclasses import dataclass
from typing import TYPE_CHECKING, Any

from . import _gen as pb
from ._gen import analysis_pb2_grpc
from .client import mapped_errors

if TYPE_CHECKING:
    from .client import TapConnection

# Size of each uploaded chunk.
ANALYSIS_CHUNK_BYTES = 1 << 20
# Extra deadline for the upload itself, on top of the analysis timeout.
_UPLOAD_SLACK = 600.0


class JavaHeap(enum.Enum):
    """The Java heap ``HeapClassesQuery`` counts."""

    APP = "app"
    """Objects the app allocated."""
    ZYGOTE = "zygote"
    """Objects inherited from the zygote when the app's process forked."""
    IMAGE = "image"
    """Objects of the boot image."""
    ALL = "all"


_HEAPS = {
    JavaHeap.APP: pb.JAVA_HEAP_APP,
    JavaHeap.ZYGOTE: pb.JAVA_HEAP_ZYGOTE,
    JavaHeap.IMAGE: pb.JAVA_HEAP_IMAGE,
    JavaHeap.ALL: pb.JAVA_HEAP_ALL,
}


@dataclass(frozen=True)
class HeapClassesQuery:
    """Instances and bytes per class in a heap dump or in a trace's heap graph.

    ``package_name`` keeps only that process's heap: a trace's heap graph names its process, an
    ``am dumpheap`` file does not (a filter there matches nothing)."""

    heap: JavaHeap = JavaHeap.APP
    include_unreachable: bool = False
    """Count garbage that was not yet collected too."""
    package_name: str | None = None


@dataclass(frozen=True)
class AppStartup:
    """One app startup as Android recorded it, on the trace's clock."""

    package_name: str
    startup_type: str
    """``cold``, ``warm``, ``hot``, or empty when Android did not say."""
    ts_ns: int
    duration_ns: int
    """From the intent to the first frame."""
    time_to_initial_display_ns: int | None
    time_to_full_display_ns: int | None
    """Only when the app called ``reportFullyDrawn``."""


@dataclass(frozen=True)
class TraceFrame:
    """One frame from Android's frame timeline."""

    ts_ns: int
    duration_ns: int
    expected_duration_ns: int | None
    """The frame's deadline."""
    layer_name: str
    jank_types: tuple[str, ...]
    """Why the frame missed its deadline ("App Deadline Missed", "Buffer Stuffing", ...); empty = on time."""
    present_type: str
    """"On-time Present", "Late Present", "Dropped Frame", ..."""
    on_time_finish: bool
    gpu_composition: bool

    @property
    def janky(self) -> bool:
        return bool(self.jank_types)


@dataclass(frozen=True)
class HeapClass:
    class_name: str
    heap: str
    """``app``, ``zygote`` or ``image``."""
    instances: int
    shallow_bytes: int
    """Sum of the instances' own sizes."""
    native_bytes: int
    """Native memory attributed to them (bitmaps and the like)."""


@dataclass(frozen=True)
class SqlRows:
    """One SQL query's result; cells are ``int``, ``float``, ``str``, ``bytes`` or ``None``."""

    columns: tuple[str, ...]
    rows: tuple[tuple[Any, ...], ...]

    def as_dicts(self) -> list[dict[str, Any]]:
        """Each row as column name to value, in column order."""
        return [dict(zip(self.columns, row)) for row in self.rows]


@dataclass(frozen=True)
class TraceAnalysis:
    """What ``Analysis.trace`` found; each part is empty when it was not asked for."""

    startups: tuple[AppStartup, ...]
    """In time order."""
    frames: dict[str, tuple[TraceFrame, ...]]
    """For each package of ``frames_of``, its frames in time order (empty when the trace has none)."""
    heap_classes: tuple[HeapClass, ...]
    """Largest shallow size first."""
    sql: tuple[SqlRows, ...]
    """One per ``sql`` query, in order."""
    trace_processor_version: str


@dataclass(frozen=True)
class HeapLeak:
    signature: str
    """Stable across dumps: the path's suspect references, hashed."""
    short_description: str
    """The leaking object's class and the path's first suspect reference."""
    library_description: str | None
    """For a library leak, what is known about it; ``None`` for an application leak."""
    retained_heap_bytes: int | None
    """``None`` when the retained size was not computed."""
    retained_object_count: int | None
    traces: tuple[str, ...]
    """Each from a GC root to the leaking object, as Shark prints it."""


@dataclass(frozen=True)
class HeapLeaks:
    """What ``Analysis.leaks`` found."""

    application_leaks: tuple[HeapLeak, ...]
    """Leaks in the app's own code; the same reference path is one leak with several traces."""
    library_leaks: tuple[HeapLeak, ...]
    """Known leaks of Android or of a library (Shark's ``AndroidReferenceMatchers``)."""
    unreachable_objects: int
    """Objects Android has finished with that nothing keeps any more."""
    metadata: dict[str, str]
    """What Shark read about the device and app, e.g. ``Build.VERSION.SDK_INT``."""
    analysis_duration_ms: int


@dataclass(frozen=True)
class CpuFunction:
    """A function in one library, dex file or executable."""

    name: str
    """Demangled; empty when the file has no symbol there (all such frames of the file together)."""
    file: str
    self_samples: int
    """Samples taken while the function itself ran."""
    total_samples: int
    """Samples taken while it, or anything it called, ran."""
    self_event_count: int
    total_event_count: int


@dataclass(frozen=True)
class CpuThread:
    thread_id: int
    process_id: int
    name: str
    """As the kernel keeps it: at most 15 characters."""
    samples: int
    event_count: int

    @property
    def is_main(self) -> bool:
        return self.thread_id == self.process_id


@dataclass(frozen=True)
class CpuStack:
    """One distinct call stack of one thread."""

    thread_id: int
    functions: tuple[CpuFunction, ...]
    """From the innermost."""
    samples: int
    event_count: int


@dataclass(frozen=True)
class CpuProfileReport:
    """What ``Analysis.cpu_profile`` found. A sample is one interruption of a running thread; its
    event count is what it stands for: with the default ``cpu-clock`` event, nanoseconds on a CPU."""

    functions: tuple[CpuFunction, ...]
    """Largest self event count first."""
    threads: tuple[CpuThread, ...]
    """Largest event count first."""
    stacks: tuple[CpuStack, ...]
    """Largest event count first; empty unless asked for."""
    event: str
    """The event summed."""
    events: tuple[str, ...]
    """Every event the profile recorded."""
    samples: int
    event_count: int
    lost_samples: int
    """Samples dropped while recording, of every event and thread."""
    package_name: str
    android_api: int | None
    """API level of the device the profile was recorded on; ``None`` when the profile does not say
    (Android 10)."""
    simpleperf_version: str


class Analysis:
    """Analysis of files on this machine by the Tap server; obtain with ``TapConnection.analysis``.

    .. code-block:: python

        trace = device.stop_system_trace("build/traces/launch.perfetto-trace")
        result = connection.analysis.trace(trace.path, startups=True, frames_of=["com.example"])
        leaks = connection.analysis.leaks(app.dump_heap("build/heap/after.hprof").path)
        busiest = connection.analysis.cpu_profile(profile.path, main_thread_only=True).functions[0]
    """

    def __init__(self, connection: TapConnection):
        self._connection = connection
        self._stub = analysis_pb2_grpc.AnalysisServiceStub(connection.client.channel)

    def trace(
        self,
        path: str | os.PathLike[str],
        *,
        startups: bool = False,
        frames_of: Sequence[str] = (),
        heap_classes: HeapClassesQuery | bool | None = None,
        sql: Sequence[str] = (),
        mapping: str | os.PathLike[str] | None = None,
        timeout: float = 600.0,
    ) -> TraceAnalysis:
        """Uploads the trace at ``path`` and runs the queries asked for, all in one Trace Processor
        load. Perfetto traces, ART method traces and hprof heap dumps load; simpleperf profiles do
        not (``cpu_profile``).

        ``startups``: every app startup in the trace (needs the ``am`` and ``wm`` atrace
        categories). ``frames_of``: the frames each of these apps drew (Android 12+, the
        ``frame_timeline`` data source). ``heap_classes``: instances and bytes per class (``True``
        for the app heap's reachable objects). ``sql``: PerfettoSQL queries, run in order; each may
        ``INCLUDE PERFETTO MODULE``. ``mapping``: the R8 / ProGuard ``mapping.txt`` of the build the
        file came from; it restores the class names of ``heap_classes`` (and only those: ``sql`` rows
        keep the file's names). ``timeout``: loading plus every query, in seconds."""
        if isinstance(frames_of, str) or isinstance(sql, str):
            raise TypeError("frames_of and sql take a sequence of strings, not one string")
        query = HeapClassesQuery() if heap_classes is True else heap_classes or None
        if not (startups or frames_of or query or sql):
            raise ValueError("ask for at least one of startups, frames_of, heap_classes and sql")
        if mapping is not None and query is None:
            raise ValueError("a mapping restores heap_classes names only: ask for heap_classes")
        header = pb.TraceAnalysisHeader(
            client_connection_id=self._connection.id,
            size_bytes=os.path.getsize(path),  # raises for a missing file before any RPC
            startups=startups,
            frame_packages=list(frames_of),
            sql=list(sql),
            mapping_size_bytes=_size(mapping),
            timeout_ms=int(timeout * 1000),
        )
        if query is not None:
            header.heap_classes.CopyFrom(pb.HeapClassesQuery(
                heap=_HEAPS[query.heap],
                include_unreachable=query.include_unreachable,
                package_name=query.package_name or "",
            ))
        parts = _upload(pb.AnalyzeTraceRequest, header, path, mapping)
        with mapped_errors():
            response = self._stub.AnalyzeTrace(parts, timeout=timeout + _UPLOAD_SLACK)
        return _trace_analysis(response)

    def leaks(
        self,
        path: str | os.PathLike[str],
        *,
        compute_retained_size: bool = True,
        mapping: str | os.PathLike[str] | None = None,
        timeout: float = 600.0,
    ) -> HeapLeaks:
        """Uploads the Android heap dump at ``path`` and finds the objects Android has finished with
        that are still strongly reachable (destroyed activities, detached views and fragments,
        cleared view models...), each with the shortest reference path that holds it. A JVM heap
        dump is refused: Shark needs the Android metadata in the dump.

        ``compute_retained_size``: also compute how much memory each leak keeps alive (slower).
        ``mapping``: the R8 / ProGuard ``mapping.txt`` of the dumped build. Without it a minified
        build's leaks show shortened names, and leaked fragments or view models can go unnoticed:
        Shark knows those library classes by name."""
        header = pb.FindLeaksHeader(
            client_connection_id=self._connection.id,
            size_bytes=os.path.getsize(path),
            skip_retained_size=not compute_retained_size,
            mapping_size_bytes=_size(mapping),
            timeout_ms=int(timeout * 1000),
        )
        parts = _upload(pb.FindLeaksRequest, header, path, mapping)
        with mapped_errors():
            response = self._stub.FindLeaks(parts, timeout=timeout + _UPLOAD_SLACK)
        return HeapLeaks(
            application_leaks=tuple(_leak(leak) for leak in response.application_leaks),
            library_leaks=tuple(_leak(leak) for leak in response.library_leaks),
            unreachable_objects=response.unreachable_objects,
            metadata=dict(response.metadata),
            analysis_duration_ms=response.analysis_duration_ms,
        )


    def cpu_profile(
        self,
        path: str | os.PathLike[str],
        *,
        event: str = "",
        main_thread_only: bool = False,
        stacks: bool = False,
        mapping: str | os.PathLike[str] | None = None,
        timeout: float = 600.0,
    ) -> CpuProfileReport:
        """Uploads the simpleperf profile at ``path`` (``app.cpu_profile``, or any ``perf.data``)
        and sums its samples per function, thread and, with ``stacks``, distinct call stack (what
        a flame graph is drawn from).

        ``event``: the event to sum when the profile recorded several; empty = the first.
        ``main_thread_only``: only samples of the app's main (UI) thread. ``mapping``: the R8 /
        ProGuard ``mapping.txt`` of the profiled build. The server needs ``--simpleperf``."""
        header = pb.CpuProfileHeader(
            client_connection_id=self._connection.id,
            size_bytes=os.path.getsize(path),
            mapping_size_bytes=_size(mapping),
            event=event,
            main_thread_only=main_thread_only,
            stacks=stacks,
            timeout_ms=int(timeout * 1000),
        )
        parts = _upload(pb.AnalyzeCpuProfileRequest, header, path, mapping)
        with mapped_errors():
            response = self._stub.AnalyzeCpuProfile(parts, timeout=timeout + _UPLOAD_SLACK)
        functions = [
            CpuFunction(f.name, f.file, f.self_samples, f.total_samples, f.self_event_count, f.total_event_count)
            for f in response.functions
        ]
        return CpuProfileReport(
            functions=tuple(functions),
            threads=tuple(CpuThread(t.thread_id, t.process_id, t.name, t.samples, t.event_count) for t in response.threads),
            stacks=tuple(
                CpuStack(s.thread_id, tuple(functions[i] for i in s.functions), s.samples, s.event_count)
                for s in response.stacks
            ),
            event=response.event,
            events=tuple(response.events),
            samples=response.samples,
            event_count=response.event_count,
            lost_samples=response.lost_samples,
            package_name=response.package_name,
            android_api=response.android_api if response.HasField("android_api") else None,
            simpleperf_version=response.simpleperf_version,
        )


def _size(path) -> int:
    return 0 if path is None else os.path.getsize(path)


def _upload(request, header, path, mapping) -> Iterator[Any]:
    yield request(header=header)
    for source, field in ((mapping, "mapping_chunk"), (path, "chunk")):
        if source is None:
            continue
        with open(source, "rb") as file:
            while data := file.read(ANALYSIS_CHUNK_BYTES):
                yield request(**{field: data})


def _optional(message, field: str) -> int | None:
    return getattr(message, field) if message.HasField(field) else None


def _value(value: pb.SqlValue) -> Any:
    kind = value.WhichOneof("value")
    return None if kind is None else getattr(value, kind)


def _trace_analysis(response: pb.AnalyzeTraceResponse) -> TraceAnalysis:
    return TraceAnalysis(
        startups=tuple(
            AppStartup(
                package_name=s.package_name,
                startup_type=s.startup_type,
                ts_ns=s.ts_ns,
                duration_ns=s.duration_ns,
                time_to_initial_display_ns=_optional(s, "time_to_initial_display_ns"),
                time_to_full_display_ns=_optional(s, "time_to_full_display_ns"),
            )
            for s in response.startups
        ),
        frames={
            package.package_name: tuple(
                TraceFrame(
                    ts_ns=f.ts_ns,
                    duration_ns=f.duration_ns,
                    expected_duration_ns=_optional(f, "expected_duration_ns"),
                    layer_name=f.layer_name,
                    jank_types=tuple(f.jank_types),
                    present_type=f.present_type,
                    on_time_finish=f.on_time_finish,
                    gpu_composition=f.gpu_composition,
                )
                for f in package.frames
            )
            for package in response.frames
        },
        heap_classes=tuple(
            HeapClass(c.class_name, c.heap, c.instances, c.shallow_bytes, c.native_bytes)
            for c in response.heap_classes
        ),
        sql=tuple(
            SqlRows(
                columns=tuple(result.columns),
                rows=tuple(tuple(_value(v) for v in row.values) for row in result.rows),
            )
            for result in response.sql
        ),
        trace_processor_version=response.trace_processor_version,
    )


def _leak(leak: pb.HeapLeak) -> HeapLeak:
    return HeapLeak(
        signature=leak.signature,
        short_description=leak.short_description,
        library_description=leak.library_description or None,
        retained_heap_bytes=_optional(leak, "retained_heap_bytes"),
        retained_object_count=_optional(leak, "retained_object_count"),
        traces=tuple(leak.traces),
    )
