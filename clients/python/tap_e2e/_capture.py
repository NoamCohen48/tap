"""``Device.capture``: every kind of evidence at once."""

from __future__ import annotations

import concurrent.futures
from collections.abc import Callable
from typing import TYPE_CHECKING

from .models import Capture

if TYPE_CHECKING:
    from .device import Device


def capture(device: Device, timeout: float) -> Capture:
    parts: dict[str, Callable[[], object]] = {
        Capture.SCREENSHOT: lambda: device.screenshot(timeout),
        Capture.HIERARCHY: lambda: device.dump_hierarchy(timeout),
        Capture.DEVICE_INFO: device.info,
        Capture.DRIVER_LOG: device.driver_log,
        Capture.LOGS: lambda: device.device_logs(timeout),
    }
    produced: dict[str, object] = {}
    failures: dict[str, BaseException] = {}
    # A straggler is abandoned, not joined: its own gRPC deadline ends it later.
    pool = concurrent.futures.ThreadPoolExecutor(max_workers=len(parts), thread_name_prefix="tap-capture")
    try:
        futures = {name: pool.submit(produce) for name, produce in parts.items()}
        concurrent.futures.wait(futures.values(), timeout=timeout)
        for name, future in futures.items():
            if not future.done():
                failures[name] = TimeoutError(f"{name} of {device.serial} not produced within {timeout}s")
            elif (error := future.exception()) is not None:
                failures[name] = error
            else:
                produced[name] = future.result()
    finally:
        pool.shutdown(wait=False, cancel_futures=True)
    return Capture(
        device.serial,
        produced.get(Capture.SCREENSHOT),  # type: ignore[arg-type]
        produced.get(Capture.HIERARCHY),  # type: ignore[arg-type]
        produced.get(Capture.DEVICE_INFO),  # type: ignore[arg-type]
        produced.get(Capture.DRIVER_LOG),  # type: ignore[arg-type]
        failures,
        produced.get(Capture.LOGS),  # type: ignore[arg-type]
    )
