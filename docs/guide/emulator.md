# Android Emulator

Tap exposes explicit lifecycle and device controls for the Android SDK Emulator on the daemon
host. Install the SDK Emulator and platform tools there and provision your AVD before starting
it. Tap looks for the emulator under `ANDROID_HOME`, `ANDROID_SDK_ROOT`, then `PATH`. Device
controls require local ADB, an authenticated emulator console, and an Android image that
reports its AVD name in `ro.boot.qemu.avd_name`. The console must expose a discovery path for
the running process. After a server that died, Tap puts the controls back while the emulator process or
its Android boot is still the one that was changed (a Quick Boot snapshot keeps the boot). A freshly booted emulator has none of
them left, so there is nothing to restore.

## Start, wait, and stop

Use a separate AVD and even console port per concurrent emulator. The console occupies the
specified port (5554–5682), and ADB uses the next port. Attach by the serial returned from
readiness. Tap considers Android ready when it comes online in ADB, reports boot completion, and
answers a package-manager probe. A wait timing out leaves the emulator running. A detach releases
the Tap attachment. Stopping an emulator is a separate action and requires its attachment to be
closed.

```python
from uuid import uuid4

from tap_e2e import TapClient

with TapClient.create() as client:
    print(client.list_avds())
    with client.connect("emulator-tests") as connection:
        launch_id = str(uuid4())
        connection.start_emulator(
            "My_Provisioned_AVD", 5558, headless=True, no_snapshot=True,
            launch_id=launch_id,
        )
        try:
            serial = connection.wait_emulator_ready(launch_id, timeout=120)
            with connection.attach_device(serial) as device:
                print(device.info())
        finally:
            connection.stop_emulator(launch_id)
```

Use a caller-generated ID when a CI job needs to recover the handle after a lost response.
The ID is a bearer handle valid for the daemon that started that process. Tap refuses a
second start with the same ID. Stop targets that process and takes Tap's serial lock before
signalling it. Keep the daemon alive while managing emulator lifecycle. You can also launch and
stop the emulator with your existing runner and use Tap for the attachment controls alone.

## Set network speed and latency

```python
baseline = device.get_emulator_network()
device.set_emulator_network_speed(upload_bps=128_000, download_bps=256_000)
device.set_emulator_network_latency(min_ms=150, max_ms=150)
```

Pass two zero rates for unlimited speed or two zero delays to remove the added latency. The
setters return the emulator's readback. Tap journals the original values and restores them on
detach. On modem-backed images, Tap requires an initial speed and radio type it can restore
together. Android's `set_network` controls remain available to select a route, including disabling
Wi-Fi in a cellular test.

The setters configure the emulator's QEMU Ethernet and cellular shaper. Default netsim Wi-Fi
on Emulator 36.5+ uses a different network path.
[Emulator command-line reference](https://developer.android.com/studio/run/emulator-commandline#common)

!!! note "Traffic between 10.x.x.x addresses bypasses shaping"

    The QEMU shaper skips both speed and delay controls when the IPv4 source and destination
    are in `10.0.0.0/8`. This covers traffic from the guest Ethernet address (`10.0.2.15`)
    to the host loopback alias (`10.0.2.2`) or to a host LAN address in that range. The emulator
    user docs describe the controls, and the address exemption is defined in the source.
    [QEMU shaper source](https://android.googlesource.com/platform/external/qemu/+/52d5e7b2c9dd614ffa4bd267c96a910f3ab6ca13/android/android-emu/android/shaper.c#33)

The latency setting delays eligible new IPv4 TCP connections during setup. On Emulator 37.1.11,
an API 34 guest took about 700 ms to get HTTP response headers from a host address outside
`10.0.0.0/8` with a 700 ms delay configured. At a 64 kbit/s cap, requests on the same route
could time out or complete faster than the cap would allow. Measure throughput and connection
setup time on the route your app will use. Console readback reports the configured values.
Packet capture is a separate operation.

## Inject a camera fixture

Prepare a caller-owned AVD with an app-facing camera set to `virtualscene` and an unmodified
wall or table poster. Position the scene so the app's camera sees that slot. Pass a PNG of
at most 2 MiB, with each dimension in 1–4096 pixels. Tap transfers the bytes to the host and
assigns the image to the selected poster. The app sees it through its normal camera APIs.

```python
from pathlib import Path

from tap_e2e import EmulatorPosterSlot

device.set_emulator_camera_image(
    EmulatorPosterSlot.TABLE, Path("test-qr.png").read_bytes(),
    default_baseline=True,
)
# Run the app's scanner and assert the fixture's payload.
device.clear_emulator_camera_image(EmulatorPosterSlot.TABLE)
```

Tap clears fixtures on detach. Console acknowledgement confirms the command was accepted.
Use the app's preview, capture, or decoded result to validate what the camera saw. [Android Emulator camera support](https://developer.android.com/studio/run/emulator-use-camera)

## Control emulator hardware

Use `device.emulator_action(EmulatorAction.…, …)` with the fields for that action. The
response contains the emulator's console output or sensor readback.

| Actions | Fields and requirements |
| --- | --- |
| `FOLD`, `UNFOLD`, `POSTURE` | Foldable or resizable profile. `POSTURE` takes `posture_id` (1 closed, 2 half-open, 3 opened, 4 flipped, 5 tent). Availability depends on the AVD. Restore the desired posture explicitly. |
| `SENSOR_LIST`, `SENSOR_GET`, `SENSOR_SET` | Discover enabled sensors, then use `sensor` and, for writes, `axes` in the sensor's native units. Tap restores the original value on detach. |
| `BATTERY_GET`, `BATTERY_CAPACITY`, `BATTERY_AC` | Use `capacity_percent` (0–100) or `ac_connected`. Tap restores the original values on detach. |
| `FINGER_TOUCH`, `FINGER_REMOVE` | Fingerprint support, Android API 23+, and `fingerprint_id` (1–10) for touch. Enroll the ID in Android for a successful authentication test. A touch is released on detach. |
| `CALL_LIST`, `CALL_INCOMING`, `CALL_ACCEPT`, `CALL_HOLD`, `CALL_BUSY`, `CALL_CANCEL` | Emulated modem and guest telephony support. Supply `phone_number` except for list. Tap checks incoming calls against the modem list and Android's telephony state, and ends outstanding calls it created on detach. Some modems omit active calls from the console output returned by `CALL_LIST`. Emulated calls have no audio. |
| `SMS_INCOMING` | Emulated modem and guest telephony support. Supply `phone_number` and `message`. The console acknowledges submission. Check receipt in Android. Android retains delivered messages. Use a disposable AVD when tests depend on a clean inbox. |

The Kotlin SDK uses the same models and camelCase methods. A cancelled call or lost result
after dispatch can leave the effect unknown. Check the state or the app's result before
deciding what to do next.

On Emulator 37.1.11 with an API 34 Google Play image, Android received the incoming call
and SMS with the default modem enabled. Neither reached Android when the AVD was launched
with `-feature -ModemSimulator`.
