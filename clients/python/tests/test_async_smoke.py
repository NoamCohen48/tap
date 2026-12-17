"""Exercise the async SDK with the same daemon and fixture app as the sync suite."""

import asyncio

from conftest import APK, PACKAGE
from tap_e2e import AsyncTapClient, ToastShownEvent, res, text


def test_async_smoke_and_cancelled_action_release_lease(tap_client, tap_config):
    serial = tap_config.serials[0]
    endpoint = tap_client.endpoint
    # Install through the sync SDK during setup. The async smoke starts with a preinstalled app.
    with tap_client.connect("async smoke setup") as setup:
        with setup.attach_device(serial) as device:
            device.app(PACKAGE).install(APK)

    async def smoke():
        async with AsyncTapClient(endpoint.address, endpoint.token) as client:
            async with client.connect("async smoke") as connection:
                async with connection.attach_device(serial, wait_for_device=10) as device:
                    app = device.app(PACKAGE)
                    await app.cold_launch(".MainActivity")
                    button = await app.wait(res("view_button")).visible()
                    await button.tap()
                    await app.wait(text("View tapped"), timeout=10).visible()
                    screenshot = await device.screenshot()
                    assert screenshot.width > 0 and screenshot.height > 0

                    await app.cold_launch(".FormActivity")
                    button = await app.wait(res("toast_button")).visible()
                    async with device.events.stream(ToastShownEvent, package=PACKAGE, timeout=20) as toasts:
                        action = asyncio.create_task(button.tap(count=12, interval=0.8, timeout=20))
                        try:
                            first = await anext(toasts)
                            assert first.text == "Saved 1"
                            assert not action.done()
                        finally:
                            action.cancel()
                            results = await asyncio.gather(action, return_exceptions=True)
                        assert isinstance(results[0], asyncio.CancelledError)
            async with client.connect("async reattach") as next_connection:
                async with next_connection.attach_device(serial, wait_for_device=10) as device:
                    assert (await device.info()).api_level > 0

    asyncio.run(asyncio.wait_for(smoke(), timeout=90))
