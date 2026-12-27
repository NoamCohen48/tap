"""What the Wi-Fi calls of ``Device`` share: their time budget, errors and answers."""
# pyright: reportAttributeAccessIssue=false, reportArgumentType=false, reportCallIssue=false

from __future__ import annotations

from typing import TYPE_CHECKING

from . import _gen as pb
from ._timeouts import RPC_DEADLINE_SLACK
from .client import mapped_errors
from ._proto import _named
from .errors import ServerError, WifiError
from .models import FailureReason, SavedWifiNetwork, WifiAccessPoint, WifiSecurity

if TYPE_CHECKING:
    from .device import Device


def timeout_ms(seconds: float) -> int:
    if not 0.001 <= seconds <= 120:
        raise ValueError("Wi-Fi timeout must be between 0.001 and 120 seconds")
    return round(seconds * 1000)


def access_points(found) -> tuple[WifiAccessPoint, ...]:
    return tuple(
        WifiAccessPoint(point.ssid, point.bssid, point.frequency_mhz, point.signal_dbm, point.age_ms if point.HasField("age_ms") else None,
                        _securities(point.security), point.capabilities)
        for point in found)


def saved_networks(saved) -> tuple[SavedWifiNetwork, ...]:
    return tuple(SavedWifiNetwork(network.network_id, network.ssid, _securities(network.security)) for network in saved)


def _securities(numbers) -> tuple[WifiSecurity, ...]:
    return tuple(_named(WifiSecurity, pb.WifiSecurity, number, "WIFI_SECURITY_", WifiSecurity.OTHER) for number in numbers)


def security_number(security: WifiSecurity | None) -> int | None:
    if security is None:
        return None
    if not isinstance(security, WifiSecurity):
        raise TypeError(f"security is a WifiSecurity, such as WifiSecurity.WPA2_PERSONAL, not {security!r}")
    return pb.WifiSecurity.Value(f"WIFI_SECURITY_{security.name}")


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
