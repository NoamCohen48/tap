"""What the Wi-Fi calls of ``Device`` share: their time budget, errors and tables."""
# pyright: reportAttributeAccessIssue=false, reportArgumentType=false, reportCallIssue=false

from __future__ import annotations

from typing import TYPE_CHECKING

from ._timeouts import RPC_DEADLINE_SLACK
from .client import mapped_errors
from .errors import ServerError, WifiError
from .models import FailureReason

if TYPE_CHECKING:
    from .device import Device


def timeout_ms(seconds: float) -> int:
    if not 0.001 <= seconds <= 120:
        raise ValueError("Wi-Fi timeout must be between 0.001 and 120 seconds")
    return round(seconds * 1000)


def table(output: str) -> str:
    return "".join(char if char.isprintable() or char in "\n\t" else ascii(char)[1:-1] for char in output)


def call(device: Device, operation: str, rpc, request_type, wait_timeout: float, **fields):
    device._ensure_usable(operation)
    request = request_type(client_connection_id=device.owner_connection.id,
                           attached_device_id=device.attached_device_id, **fields)
    try:
        with mapped_errors(device.serial):
            return rpc(request, timeout=wait_timeout + RPC_DEADLINE_SLACK)
    except ServerError as error:
        if error.reason is FailureReason.INVALID_ARGUMENT:
            raise ValueError(error.details) from error
        if error.reason in (FailureReason.DEVICE_SETTING, FailureReason.ADB_FAILED, FailureReason.ADB_TIMEOUT,
                            FailureReason.UNSUPPORTED_API, FailureReason.DRIVER_COMMAND):
            raise WifiError(error.details, error.outcome) from error
        raise
