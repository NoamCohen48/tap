"""The requests that start performance captures, system traces and app profiles, checked first."""
# pyright: reportAttributeAccessIssue=false, reportArgumentType=false, reportCallIssue=false

from __future__ import annotations

from collections.abc import Sequence

from . import _gen as pb

_CALL_GRAPHS = {
    "dwarf": pb.CpuSamplingConfig.CALL_GRAPH_DWARF,
    "frame_pointer": pb.CpuSamplingConfig.CALL_GRAPH_FRAME_POINTER,
    "none": pb.CpuSamplingConfig.CALL_GRAPH_NONE,
}


def capture_request(
    package_name: str, frames: bool, frame_interval: float, memory_interval: float | None,
    process_interval: float | None, max_seconds: int, identity: dict[str, str],
) -> pb.StartPerformanceCaptureRequest:
    if not (frames or memory_interval is not None or process_interval is not None):
        raise ValueError("sample frames, memory or process")
    if not 0.1 <= frame_interval <= 2:
        raise ValueError("frame_interval must be 0.1 to 2 seconds")
    if memory_interval is not None and not 0.25 <= memory_interval <= 60:
        raise ValueError("memory_interval must be 0.25 to 60 seconds")
    if process_interval is not None and not 0.05 <= process_interval <= 60:
        raise ValueError("process_interval must be 0.05 to 60 seconds")
    if not 1 <= max_seconds <= 3600:
        raise ValueError("max_seconds must be 1 to 3600")
    return pb.StartPerformanceCaptureRequest(
        **identity,
        package_name=package_name,
        frames=frames,
        frame_interval_ms=round(frame_interval * 1000),
        memory_interval_ms=round(memory_interval * 1000) if memory_interval is not None else 0,
        process_interval_ms=round(process_interval * 1000) if process_interval is not None else 0,
        max_seconds=max_seconds,
    )


def trace_request(
    app_packages: Sequence[str], categories: Sequence[str], buffer_size_kb: int, max_seconds: int,
    native_heap_packages: Sequence[str], native_heap_sampling_bytes: int, java_heap_packages: Sequence[str],
    config_text: str | None,
) -> pb.StartSystemTraceRequest:
    if config_text is not None:
        if (
            app_packages or categories or buffer_size_kb != 32768 or max_seconds != 60
            or native_heap_packages or java_heap_packages or native_heap_sampling_bytes != 4096
        ):
            raise ValueError("config_text replaces the built-in config's options")
        return pb.StartSystemTraceRequest(config_text=config_text)
    if any(isinstance(names, str) for names in (app_packages, categories, native_heap_packages, java_heap_packages)):
        raise TypeError("app_packages, categories and the heap packages are sequences of names")
    if not 1 <= native_heap_sampling_bytes <= 16777216:
        raise ValueError("native_heap_sampling_bytes must be 1 to 16777216")
    if not 1024 <= buffer_size_kb <= 524288:
        raise ValueError("buffer_size_kb must be 1024 to 524288")
    if not 1 <= max_seconds <= 3600:
        raise ValueError("max_seconds must be 1 to 3600")
    return pb.StartSystemTraceRequest(
        built_in=pb.BuiltInTraceConfig(
            app_packages=list(app_packages),
            atrace_categories=list(categories),
            buffer_size_kb=buffer_size_kb,
            max_seconds=max_seconds,
            native_heap_packages=list(native_heap_packages),
            native_heap_sampling_bytes=native_heap_sampling_bytes,
            java_heap_packages=list(java_heap_packages),
        )
    )


def cpu_request(
    package_name: str, frequency_hz: int, event: str, call_graph: str, max_seconds: int
) -> pb.StartAppProfileRequest:
    if not 1 <= frequency_hz <= 20000:
        raise ValueError("frequency_hz must be 1 to 20000")
    if not 1 <= max_seconds <= 3600:
        raise ValueError("max_seconds must be 1 to 3600")
    if call_graph not in _CALL_GRAPHS:
        raise ValueError("call_graph must be dwarf, frame_pointer or none")
    return pb.StartAppProfileRequest(
        package_name=package_name,
        cpu_sampling=pb.CpuSamplingConfig(
            frequency_hz=frequency_hz,
            event=event,
            call_graph=_CALL_GRAPHS[call_graph],
            max_seconds=max_seconds,
        ),
    )


def method_request(package_name: str, sampling_interval_us: int, every_call: bool) -> pb.StartAppProfileRequest:
    if not 100 <= sampling_interval_us <= 1_000_000:
        raise ValueError("sampling_interval_us must be 100 to 1000000")
    return pb.StartAppProfileRequest(
        package_name=package_name,
        method_trace=pb.MethodTraceConfig(sampling_interval_us=sampling_interval_us, every_call=every_call),
    )
