"""Join SDK-owned cleanup while preserving caller cancellation."""

from __future__ import annotations

import asyncio
from collections.abc import Awaitable, Callable
from typing import Any, Protocol, TypeVar

_T = TypeVar("_T")
_Response = TypeVar("_Response", covariant=True)


class _Rpc(Awaitable[_Response], Protocol[_Response]):
    def cancel(self) -> bool: ...


def _consume_result(task: asyncio.Future[Any]) -> None:
    if not task.cancelled():
        task.exception()


async def _await_rpc(call: _Rpc[_T], stopped: Callable[[], Exception]) -> _T:
    """Keep local gRPC call cancellation distinct from cancellation of its caller."""
    pending = asyncio.ensure_future(call)
    try:
        await asyncio.wait((pending,))
    except asyncio.CancelledError:
        call.cancel()
        pending.add_done_callback(_consume_result)
        raise
    if pending.cancelled():
        raise stopped()
    return pending.result()


def _record_cleanup(primary: BaseException, error: BaseException) -> None:
    errors = getattr(primary, "tap_cleanup_errors", ())
    if error is primary or any(previous is error for previous in errors):
        return
    setattr(primary, "tap_cleanup_errors", (*errors, error))
    if hasattr(primary, "add_note"):
        primary.add_note(f"Tap cleanup failed: {error}")


async def _finish(task: asyncio.Task[_T], primary: BaseException | None = None) -> _T | None:
    """Join owned cleanup without letting repeated cancellation interrupt it."""
    cancellation = None
    while not task.done():
        try:
            await asyncio.shield(task)
        except asyncio.CancelledError as error:
            if not task.cancelled() and cancellation is None:
                cancellation = error
        except Exception:
            break
    try:
        result = task.result()
    except BaseException as error:
        existing = primary or cancellation
        if existing is None:
            raise
        _record_cleanup(existing, error)
        result = None
    if cancellation is not None and primary is None:
        raise cancellation
    return result


async def _close_all(tasks: list[asyncio.Task[Any]]) -> None:
    results = await asyncio.gather(*tasks, return_exceptions=True)
    errors = [result for result in results if isinstance(result, BaseException)]
    if errors:
        for error in errors[1:]:
            _record_cleanup(errors[0], error)
        raise errors[0]
