"""Every ``tap-agent`` verb and MCP tool, one module per area; see ``registry`` for how to add one."""

# Imported for their commands, in the order of `tap-agent --help`.
from . import apps, device_data, emulator, events, history, input, media, profiling, screen, sessions, setup, steps, system  # noqa: E402,F401,I001
from .registry import COMMANDS

__all__ = ["COMMANDS"]
