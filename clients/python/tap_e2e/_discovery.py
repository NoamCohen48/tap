"""Where a server records itself in the state dir, and what to say when none can be used.

A server of API epoch N writes ``<state dir>/epoch-N/daemon.json``, so servers of different
epochs run side by side. Tap 0.5.0 and older wrote ``<state dir>/daemon.json``.
"""

from __future__ import annotations

import json
import pathlib
import re
from collections.abc import Callable

from ._gen.engine_version import API_COMPATIBILITY, ENGINE_VERSION

_EPOCH_DIRECTORY = re.compile(r"epoch-([0-9]+)")


def server_directory(root: pathlib.Path) -> pathlib.Path:
    """The directory of the server this client can use, under the state dir ``root``."""
    return root / f"epoch-{API_COMPATIBILITY}"


def read_descriptor(directory: pathlib.Path) -> dict | None:
    """``directory/daemon.json``; None when absent, unreadable or without a usable port."""
    try:
        descriptor = json.loads((directory / "daemon.json").read_text())
    except (OSError, ValueError, RecursionError):
        return None
    if not isinstance(descriptor, dict):
        return None
    port = descriptor.get("port")
    if type(port) is not int or not 0 < port < 65536:
        return None
    return descriptor


def _other_descriptors(root: pathlib.Path) -> list[tuple[int | None, dict]]:
    """``(epoch, descriptor)`` of the servers recorded for other epochs; epoch None is the one
    Tap 0.5.0 and older wrote."""
    try:
        names = [path.name for path in root.iterdir()]
    except OSError:
        names = []
    epochs = sorted(
        (int(match.group(1)), name)
        for name in names
        if (match := _EPOCH_DIRECTORY.fullmatch(name)) and name != server_directory(root).name
    )
    found = [(None, read_descriptor(root))]
    found += [(epoch, read_descriptor(root / name)) for epoch, name in epochs]
    return [(epoch, descriptor) for epoch, descriptor in found if descriptor]


def no_server_message(root: pathlib.Path, alive: Callable[[dict], bool]) -> str:
    """Why discovery failed, naming the servers ``alive`` finds running for other clients. Blocks."""
    message = f"no running tap server for API epoch {API_COMPATIBILITY} in {root}; run `tap start`"
    running = []
    for epoch, descriptor in _other_descriptors(root):
        try:
            if not alive(descriptor):
                continue
        except Exception:  # a descriptor nothing can dial must not replace the real error
            continue
        version = descriptor.get("daemonVersion")
        name = f"tap {version}" if isinstance(version, str) and version else "tap of an unknown version"
        running.append(name if epoch is None else f"{name} (API epoch {epoch})")
    if not running:
        return message
    together = "both" if len(running) == 1 else "all"
    return (
        f"{message}. Running there: {', '.join(running)}, which this client cannot use; start the "
        f"`tap` that matches this client (tap-e2e {ENGINE_VERSION}), {together} can run together"
    )


def epoch_mismatch(epoch: int) -> str:
    """A server reached by an explicit address speaks another API epoch."""
    return (
        f"the tap server reports API compatibility {epoch}, but this client requires "
        f"{API_COMPATIBILITY}; point TAP_SERVER (or the address you passed) at a server of API "
        f"epoch {API_COMPATIBILITY}"
    )
