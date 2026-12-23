"""Device acceptance of the crawler; run only with an emulator in TAP_SERIALS and a running server."""

from __future__ import annotations

import os
import pathlib

import pytest
from tap_e2e import TapClient, res
from tap_e2e.proto import app_map_pb2, app_map_pb2_grpc
from tap_explorer.crawler.rules import Rules
from tap_explorer.crawler.run import Job, crawl

PACKAGE = "io.github.noamcohen48.tap.fixture"
APK = pathlib.Path(
    os.environ.get("TAP_FIXTURE_APK")
    or pathlib.Path(__file__).parents[4]
    / "fixture-app/build/outputs/apk/debug/fixture-app-debug.apk"
)
EMULATORS = [
    serial
    for serial in os.environ.get("TAP_SERIALS", "").split(",")
    if serial.startswith("emulator-")
]

pytestmark = pytest.mark.skipif(
    not EMULATORS, reason="device test: name an emulator in TAP_SERIALS to run it"
)


def test_finds_the_shops_screens_and_presses_no_trap() -> None:
    serial = EMULATORS[0]
    map_name = "crawler-device-test"
    with TapClient.create() as client:
        with client.connect("crawler test") as connection:
            with connection.attach_device(serial) as device:
                device.app(PACKAGE).install(str(APK))
        maps = app_map_pb2_grpc.AppMapServiceStub(client.channel)
        try:
            done = crawl(
                client,
                Job(
                    PACKAGE,
                    map_name,
                    serial,
                    ".ShopActivity",
                    Rules(fields={"password": "open sesame"}),
                    clear_data=True,
                    max_actions=150,
                ),
                print,
            )
            saved = maps.GetMap(app_map_pb2.GetMapRequest(map_name=map_name)).map
        finally:
            maps.DeleteMap(app_map_pb2.DeleteMapRequest(map_name=map_name))
        with client.connect("crawler test") as connection:
            with connection.attach_device(serial) as device:
                shop = device.app(PACKAGE)
                shop.cold_launch(".ShopActivity")
                traps = shop.element(res("shop_traps")).text()

    print(done.text())
    assert traps == "Traps: none"
    names = {screen.name for screen in saved.screens}
    assert {
        "No reviews yet",
        "Your card will be charged 12.00",
        "Step 2 of 2",
        "Members only",
        "Delete 3 old files?",
    } <= names
    held = {control for _, control, _ in done.unopened()}
    assert {"Buy now", "Empty basket", "Continue", "Send", "Pay 12.00", "Sign out", "OK", "Konto löschen"} <= held
    assert any("broken on purpose" in crash for crash in done.result.crashes)
    assert any(screen.unopened for screen in saved.screens)
    assert all(lane.crawled for lane in saved.lanes)
