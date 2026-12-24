"""Sessions of an app that is learned add to its map by themselves, however they end."""

from __future__ import annotations

import os
import subprocess
import sys
import time

import pytest
from fixture import APK, PACKAGE
from tap_e2e import TapClient, res, text
from tap_e2e.proto import app_map_pb2 as pb
from tap_e2e.proto import app_map_pb2_grpc, history_pb2, history_pb2_grpc

SERIAL = os.environ.get("TAP_SERIALS", "").split(",")[0]
pytestmark = pytest.mark.skipif(not SERIAL, reason="device test: name a device in TAP_SERIALS")
MAP = "learning-device-test"
HOME, BASKET, CATALOGUE, PRODUCT = "Traps: none", "1 product", "Product 1, Product 2", "Product 2"
# Before each of the five inputs on the shop.
VISITS = 5


def use(client: TapClient, *, learn: bool = True, then=lambda: None) -> str:
    """Goes through the shop as any session does, and says which connection that was."""
    with client.connect("learning test") as connection:
        with connection.attach_device(SERIAL, learn=learn) as device:
            assert (PACKAGE in device.learned_packages) == learn
            shop = device.app(PACKAGE)
            shop.cold_launch(".ShopActivity")
            # A screen is kept as it was when the next input came: be there first.
            shop.element(res("shop_basket")).tap()
            shop.element(res("shop_basket_page")).wait().visible()
            device.press_back()
            shop.element(res("shop_catalogue")).wait().visible()
            shop.element(res("shop_catalogue")).tap()
            shop.element(text("Product 2")).wait().visible()
            shop.element(text("Product 2")).tap()
            shop.element(res("shop_buy")).wait().visible()
            device.press_back()
            then()
        return connection.id


@pytest.fixture
def maps():
    with TapClient.create() as client:
        stub = app_map_pb2_grpc.AppMapServiceStub(client.channel)
        if any(app.package_name == PACKAGE for app in stub.ListLearning(pb.ListLearningRequest()).apps):
            pytest.skip("the fixture app is being learned already")
        with client.connect("learning test") as connection:
            with connection.attach_device(SERIAL) as device:
                device.app(PACKAGE).install(str(APK))
        stub.SetLearning(pb.SetLearningRequest(package_name=PACKAGE, on=True, map_name=MAP))
        try:
            yield client, stub
        finally:
            stub.SetLearning(pb.SetLearningRequest(package_name=PACKAGE, on=False))
            if MAP in {one.name for one in stub.ListMaps(pb.ListMapsRequest()).maps}:
                stub.DeleteMap(pb.DeleteMapRequest(map_name=MAP))


def learned(stub, lanes: int, seconds: float = 60):
    """The map once it has [lanes] paths with all their screens; a session is added in parts."""
    until = time.monotonic() + seconds
    while True:
        app = stub.ListLearning(pb.ListLearningRequest()).apps[0]
        assert not app.stopped
        if app.visits:
            found = stub.GetMap(pb.GetMapRequest(map_name=MAP)).map
            if len(found.lanes) >= lanes and all(len(lane.visits) >= VISITS for lane in found.lanes):
                return found
        assert time.monotonic() < until, f"learned: {app}"
        time.sleep(1)


def test_sessions_add_themselves_to_the_map(maps) -> None:
    client, stub = maps
    connection = use(client)
    found = learned(stub, 1)
    names = {one.id: one.name for one in found.screens}
    ways = {(names.get(a.from_screen_id, ""), names[a.to_screen_id]) for a in found.arrows}
    print(names, ways)
    assert all(lane.learned for lane in found.lanes)
    assert set(names.values()) == {HOME, BASKET, CATALOGUE, PRODUCT}
    assert {("", HOME), (HOME, BASKET), (BASKET, HOME), (HOME, CATALOGUE), (CATALOGUE, PRODUCT)} <= ways
    assert not found.issues

    # The client asked for no screens, so its own history shows none.
    history = history_pb2_grpc.HistoryServiceStub(client.channel)
    selection = history_pb2.HistorySelection(connection_ids=[connection])
    kept = history.ReadHistory(history_pb2.ReadHistoryRequest(selection=selection)).entries
    assert kept and not [one for one in kept if one.HasField("evidence")]

    use(client, learn=False)
    use(client)
    again = learned(stub, 2)
    assert len(again.lanes) == 2
    assert {one.id for one in again.screens} == {one.id for one in found.screens}


def test_a_session_whose_client_dies_is_learned_too(maps) -> None:
    _, stub = maps
    subprocess.run([sys.executable, __file__], check=False, timeout=120, env=os.environ)
    found = learned(stub, 1, seconds=120)
    assert len(found.screens) == 4


if __name__ == "__main__":
    with TapClient.create() as dying:
        use(dying, then=lambda: os._exit(9))
