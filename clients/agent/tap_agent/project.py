"""The project an agent works in: where its routines are, and which session is its own."""

from __future__ import annotations

import hashlib
import pathlib
import re

_NAME_CHARS = 32


def root() -> pathlib.Path:
    """The root of the Git checkout (each worktree has its own), or the working directory outside one."""
    here = pathlib.Path.cwd()
    return next((place for place in (here, *here.parents) if (place / ".git").exists()), here)


def session_name() -> str:
    """The session of whoever gives no name: one per project, so that agents of two projects, whom the
    server cannot tell apart, never drive each other's device. The CLI and the MCP server of one project
    get the same. The hash tells apart directories of the same name."""
    place = root().resolve()
    name = re.sub(r"[^A-Za-z0-9._]+", "-", place.name)[:_NAME_CHARS].strip("-.")
    return "-".join(part for part in ("agent", name, hashlib.sha256(str(place).encode("utf-8", "surrogateescape")).hexdigest()[:6]) if part)
