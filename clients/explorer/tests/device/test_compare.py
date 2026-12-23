"""What changed between two editions of the shop is found, and nothing else."""

from __future__ import annotations

from fixture import APK, EMULATORS, PACKAGE, needs_emulator
from tap_e2e import EvidencePolicy, TapClient, res, text
from tap_e2e.proto import (
    HistorySelection,
    app_map_pb2,
    app_map_pb2_grpc,
)
from tap_explorer import compare

pytestmark = needs_emulator


def visit(client: TapClient, edition: int, *, account: bool) -> app_map_pb2.MapSide:
    """Goes through the shop by hand, and says which session that was."""
    with client.connect(f"edition {edition}") as connection:
        with connection.attach_device(EMULATORS[0]) as device:
            shop = device.app(PACKAGE)
            shop.install(str(APK))
            shop.clear_data()
            device.set_evidence_policy(
                EvidencePolicy(before_input=True, packages=[PACKAGE])
            )
            shop.cold_launch(".ShopActivity", extras={"edition": edition})

            def there_and_back(name: str, to: str) -> None:
                shop.element(res(name)).tap()
                # Back does not wait for the screen it leaves, and it is recorded as it was then.
                shop.element(res(to)).wait().visible()
                device.press_back()

            there_and_back("shop_basket", "shop_basket_page")
            there_and_back("shop_members", "shop_login")
            shop.element(res("shop_catalogue")).tap()
            shop.element(text("Product 2")).tap()
            shop.element(res("shop_buy")).wait().visible()
            if edition == 2:
                there_and_back("shop_wishlist", "shop_wishlist_page")
            device.press_back()
            device.press_back()
            if account:
                there_and_back("shop_account", "shop_account_page")
            shop.element(res("shop_german")).tap()
            shop.element(res("shop_german_page")).wait().visible()
            # Keeps the last screen too.
            device.press_back()
        return app_map_pb2.MapSide(
            selection=HistorySelection(connection_ids=[connection.id]),
            package_name=PACKAGE,
        )


def test_seeded_changes_are_found_and_nothing_else() -> None:
    with TapClient.create() as client:
        maps = app_map_pb2_grpc.AppMapServiceStub(client.channel)
        first, again, second = (
            visit(client, 1, account=True),
            visit(client, 1, account=True),
            visit(client, 2, account=False),
        )
        same = maps.CompareMaps(app_map_pb2.CompareMapsRequest(before=first, after=again))
        result = maps.CompareMaps(
            app_map_pb2.CompareMapsRequest(before=first, after=second)
        )

    print(compare.as_text(same), compare.as_text(result), sep="\n")
    assert not same.map.issues and not result.map.issues
    assert not same.changes
    names = {screen.id: screen.name for screen in result.map.screens}

    def controls(found) -> set[str]:
        return {one.resource_name for one in found}

    changes = {
        names[one.screen_id]: (
            compare.KINDS[one.kind],
            controls(one.added),
            controls(one.removed),
        )
        for one in result.changes
    }
    kinds = sorted(changes.values(), key=str)
    assert kinds == sorted(
        [
            ("new", set(), set()),
            ("not_reached", set(), set()),
            ("changed", {"shop_wishlist"}, set()),
            ("changed", set(), {"shop_empty"}),
            ("changed", {"shop_phone", "shop_birthday", "shop_city"}, set()),
        ],
        key=str,
    ), changes
