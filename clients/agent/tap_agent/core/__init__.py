"""The one implementation behind ``tap-agent <verb>`` and ``tap-agent mcp``.

Every method returns the short text to show. Device/session state lives in the daemon:
a session is a held connection named after it (``TapClient.connect(name, hold=...)``),
so any process — the next CLI call, an MCP server — resumes it by name. Each session's step
history (``records``) is client-owned durable intent under the private agent directory.

:class:`Agent` is put together from one class per area, each in its own module. What an area needs
of another it inherits: input reads the screen, and every area stands on ``base.AgentBase``.
"""

from __future__ import annotations

from ..step_capture import instrument
from .apps import APP_ACTIONS, APP_DATA_ACTIONS, APP_SETTLES, Apps
from .common import (
    DEFAULT_WAIT,
    EXIT_APP_DIED,
    EXIT_FAILED,
    EXIT_NO_DAEMON,
    EXIT_OK,
    EXIT_USAGE,
    AgentError,
    AppDiedStep,
    NotSent,
    command_timeout,
)
from .device_data import DEVICE_DATA_KINDS, DeviceRecords
from .emulator import Emulators
from .events import NOTIFICATION_ACTIONS, Events
from .history import Histories
from .input import ACCURACIES, KEYBOARD_ACTIONS, PANELS, PERMISSION_CHOICES, PINCHES, ROTATIONS, SCREEN_ACTIONS, Input
from .media import AUDIO_SOURCES, MICROPHONE_PRESETS, Media
from .profiling import Profiling
from .screen import WAIT_STATES, Screen
from .sessions import DEFAULT_IDLE, Sessions
from .system import CONDITIONS, System

__all__ = [
    "ACCURACIES", "APP_ACTIONS", "APP_DATA_ACTIONS", "APP_SETTLES", "AUDIO_SOURCES", "CONDITIONS", "DEFAULT_IDLE", "DEVICE_DATA_KINDS", "DEFAULT_WAIT",
    "EXIT_APP_DIED", "EXIT_FAILED", "EXIT_NO_DAEMON", "EXIT_OK", "EXIT_USAGE", "KEYBOARD_ACTIONS", "MICROPHONE_PRESETS",
    "NOTIFICATION_ACTIONS", "PANELS", "PERMISSION_CHOICES", "PINCHES", "ROTATIONS", "SCREEN_ACTIONS", "WAIT_STATES",
    "Agent", "AgentError", "AppDiedStep", "NotSent", "command_timeout",
]


@instrument
class Agent(Sessions, Input, Apps, Events, Screen, System, DeviceRecords, Media, Profiling, Emulators, Histories):
    """Agent steps against the daemon, for one session name.

    ``client`` is used as given (tests pass one); otherwise one is created on first use from
    ``TAP_SERVER``/``daemon.json`` and closed by :meth:`close`. ``out_dir`` is where screenshots
    and captures go (default ``.tap/agent`` under the working directory, or ``TAP_AGENT_DIR``).
    """
