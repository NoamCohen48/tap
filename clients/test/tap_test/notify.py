"""Wakes the page's streams when what they show changed."""

from __future__ import annotations

import asyncio
from collections.abc import AsyncGenerator

# Changes this close together reach the page as one.
QUIET_S = 0.1


class Changing:
    """A version that goes up; ``versions`` yields at once and then after each change. Every reader
    gets the newest state, never a queue of old ones, so a slow page holds nothing up."""

    def __init__(self) -> None:
        self._version = 0
        self._changed = asyncio.Event()

    def bump(self) -> None:
        self._version += 1
        self._changed.set()
        self._changed = asyncio.Event()

    async def versions(self) -> AsyncGenerator[int, None]:
        while True:
            version, changed = self._version, self._changed
            yield version
            if version == self._version:
                await changed.wait()
            await asyncio.sleep(QUIET_S)
