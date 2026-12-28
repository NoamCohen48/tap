"""The request and answer of ``Device.shell``, shared by the two SDK surfaces."""

from __future__ import annotations

from collections.abc import Mapping, Sequence
from typing import Any

from . import _gen as pb
from .models import ShellResult

DEFAULT_TIMEOUT = 30.0


def request(identity: Mapping[str, Any], command: str | Sequence[str], timeout: float) -> pb.ShellRequest:
    message = pb.ShellRequest(timeout_ms=int(timeout * 1000), **identity)
    if isinstance(command, str):
        message.script = command
    elif isinstance(command, (bytes, bytearray)):
        raise TypeError("a shell command is a str or a list of str, not bytes")
    else:
        message.arguments.values.extend(command)
        message.arguments.SetInParent()
    return message


def result(response: pb.ShellResponse) -> ShellResult:
    return ShellResult(response.exit_code, response.stdout, response.stderr)
