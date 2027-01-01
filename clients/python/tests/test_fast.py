# pyright: reportMissingImports=false
"""``fast=True``: nothing is waited for around an input, and it still does exactly what it says."""

import time

import pytest  # type: ignore[import-not-found]
from conftest import launch
from tap_e2e import DOWN, STARTS_WITH, UP, CommandError, ErrorCode, ScrollEdge, res, text


def test_every_tap_of_a_quick_series_counts_once(tap_device):
    app = launch(tap_device)
    app.wait(res("composeList")).visible()
    buttons = [app.element(res("ambiguous_button_left")), app.element(res("ambiguous_button_right"))]

    for index in range(20):
        buttons[index % 2].tap(fast=True)
    buttons[0].tap(count=3, interval=0.05, fast=True)

    app.wait(text("Ambiguous taps: left=13 right=10")).visible()


def test_gestures_are_still_recognised(tap_device):
    app = launch(tap_device, ".GestureActivity")

    app.element(res("double_tap_target")).double_tap(fast=True)
    app.wait(text("Double taps: 1"), fast=True).visible()
    app.element(res("drag_source")).drag_to(res("drop_target"), fast=True)
    app.wait(text("Dropped Card"), fast=True).visible()


def test_text_goes_to_the_field_it_was_meant_for(tap_device):
    app = launch(tap_device)
    first, second = app.element(res("view_input")), app.element(res("keyboard_input"))

    first.set_text("", fast=True)
    for _ in range(3):
        first.type_text("x", fast=True)
        second.type_text("y", fast=True)

    first.wait().text_equals("xxx")
    second.wait().text_equals("yyy")


@pytest.mark.parametrize("percent", [30, 80])
def test_a_scroll_stops_where_the_finger_lifts(tap_device, percent):
    app = launch(tap_device)
    app.wait(res("composeList")).visible()
    rows = app.elements(res("composeList").descendant(text("Item", STARTS_WITH)))
    items = app.element(res("composeList"))

    for direction in (DOWN, UP, DOWN):
        assert items.scroll(direction, percent, fast=True).edge is not ScrollEdge.UNKNOWN
        lifted = [row.bounds for row in rows.snapshots(fast=True)]
        time.sleep(0.5)
        assert [row.bounds for row in rows.snapshots()] == lifted


def test_a_fling_returns_at_once_and_knows_no_edge(tap_device):
    app = launch(tap_device, ".ShopActivity")
    app.element(res("shop_catalogue")).tap()
    app.wait(text("Product 1")).visible()

    assert app.element(res("shop_products")).fling(DOWN, fast=True).edge is ScrollEdge.UNKNOWN

    app.wait(text("Product 40")).visible()


def test_a_covered_control_is_still_refused(tap_device):
    app = launch(tap_device, ".DrawerActivity")
    app.element(res("drawer_open")).tap(fast=True)
    app.wait(res("drawer_item")).visible()

    with pytest.raises(CommandError) as failure:
        app.element(res("drawer_under")).tap(fast=True)

    assert failure.value.code is ErrorCode.NOT_INTERACTABLE
    time.sleep(0.5)
    assert "under=0" in app.element(res("drawer_status")).text()


def test_an_ordinary_wait_lets_a_sliding_drawer_come_to_rest(tap_device):
    app = launch(tap_device, ".ComposeDrawerActivity")
    app.wait(res("composeDrawerOpen")).visible()

    app.element(res("composeDrawerOpen")).tap(fast=True)
    app.wait(res("composeDrawerClose")).visible()
    app.element(res("composeDrawerClose")).tap(fast=True)
    app.wait(res("composeDrawerUnder")).visible()
    app.element(res("composeDrawerUnder")).tap(fast=True)

    app.wait(text("Compose drawer: under=1")).visible()


def test_a_double_tap_during_the_launch_animation_is_one(tap_device):
    for _ in range(3):
        app = launch(tap_device, ".GestureActivity")
        app.element(res("double_tap_target")).double_tap(fast=True)
        app.wait(text("Double taps: 1"), 3).visible()


@pytest.mark.parametrize("case", ["plain", "redraw", "clock"])
def test_a_tap_after_a_wait_for_the_next_page_lands_on_it(tap_device, case):
    app = launch(tap_device, ".PageChangeActivity", {"case": case, "delay": 200})
    app.wait(res("pages_first")).visible()

    app.element(res("pages_go")).tap(fast=True)
    app.wait(res("pages_second"), fast=True).visible()
    app.element(res("pages_next")).tap(fast=True)

    app.wait(text("Log: next on the second page")).visible()
