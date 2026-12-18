"""Models for local Android Emulator controls."""

from dataclasses import dataclass
from enum import Enum


@dataclass(frozen=True)
class EmulatorLaunch:
    """The launch ID and serial of a process started on the daemon host."""

    id: str
    serial: str


@dataclass(frozen=True)
class EmulatorNetwork:
    """QEMU Ethernet/cellular shaping. Zero rates mean unlimited."""

    upload_bps: int
    download_bps: int
    min_latency_ms: int
    max_latency_ms: int


class EmulatorPosterSlot(str, Enum):
    WALL = "WALL"
    TABLE = "TABLE"


class EmulatorAction(str, Enum):
    FOLD = "FOLD"
    UNFOLD = "UNFOLD"
    SENSOR_GET = "SENSOR_GET"
    SENSOR_SET = "SENSOR_SET"
    BATTERY_GET = "BATTERY_GET"
    BATTERY_CAPACITY = "BATTERY_CAPACITY"
    BATTERY_AC = "BATTERY_AC"
    FINGER_TOUCH = "FINGER_TOUCH"
    FINGER_REMOVE = "FINGER_REMOVE"
    CALL_INCOMING = "CALL_INCOMING"
    CALL_ACCEPT = "CALL_ACCEPT"
    CALL_CANCEL = "CALL_CANCEL"
    CALL_LIST = "CALL_LIST"
    SMS_INCOMING = "SMS_INCOMING"
    POSTURE = "POSTURE"
    SENSOR_LIST = "SENSOR_LIST"
    CALL_HOLD = "CALL_HOLD"
    CALL_BUSY = "CALL_BUSY"
