# pyright: reportMissingImports=false
"""What Tap can do in a WebView through accessibility alone, and where that ends (docs/guide/web-views.md).

``WebActivity`` shows pages of its own assets, so no network is used. What a touch did in the page is read from a
native text above it, which the page writes to.
"""

import pytest  # type: ignore[import-not-found]
from conftest import PACKAGE, launch
from tap_e2e import CommandError, ErrorCode, hint, res, text


def open_page(device, page, ready):
    app = launch(device, ".WebActivity", {"page": page})
    app.wait(ready).visible()
    return app


def logged(app, what):
    app.wait(res("web_log"), 5).text_equals(f"Log: {what}")


@pytest.fixture
def controls(tap_device):
    return open_page(tap_device, "controls", res("web_save"))


@pytest.fixture
def long(tap_device):
    return open_page(tap_device, "long", res("web_menu"))


@pytest.fixture
def changes(tap_device):
    return open_page(tap_device, "changes", res("web_load"))


# --- finding and tapping --------------------------------------------------------------------------


def test_elements_are_tapped_by_html_id_label_and_drawn_text(controls):
    for selector, said in [
        (res("web_save"), "save"),
        (text("Close panel"), "close"),  # aria-label
        (text("SIGN IN"), "upper"),  # text-transform: uppercase
        (res("web_plain"), "plain"),  # a span with a click handler
        (text("In the shadow"), "shadowed"),  # a closed shadow root
        (text("In the frame"), "framed"),
    ]:
        controls.element(selector).tap()
        logged(controls, said)


def test_what_accessibility_leaves_out_is_not_found(controls):
    assert not controls.element(text("Hidden span")).exists()  # aria-hidden
    assert not controls.element(text("Drawn text")).exists()  # drawn on a canvas
    assert not controls.element(res("web_disabled")).is_enabled()


def test_a_link_opens_the_next_page(controls):
    controls.element(text("Next page")).tap()
    controls.wait(text("Second web page")).visible()
    # Both pages have this id: nothing of the page before is kept.
    controls.element(res("web_save")).tap()
    logged(controls, "save on the second page")


def test_snapshots_mark_what_is_part_of_the_page(tap_device, controls):
    assert controls.element(res("web_save")).snapshot().web
    assert not controls.element(res("web_log")).snapshot().web
    web = {n.resource_name or n.text: n.web for n in tap_device.screen_snapshot().nodes}
    # The page's root, a plain element, one in a frame and one in a shadow root.
    assert all(web[name] for name in ("Controls", "web_title", "web_framed", "web_shadowed"))
    assert not web[f"{PACKAGE}:id/web_log"]
    assert [n.web for n in tap_device.screen_snapshot().nodes if n.class_name == "android.webkit.WebView"] == [False, True]


# --- text -----------------------------------------------------------------------------------------


def test_text_is_set_cleared_and_typed(controls):
    name = controls.element(hint("Name"))
    name.set_text("Ada ✓")
    logged(controls, "name=Ada ✓")
    assert name.text() == "Ada ✓"
    name.clear_text()
    logged(controls, "name=")

    email = controls.element(hint("Email"))
    email.type_text("a@b.c")
    email.ime_action()
    logged(controls, "enter=a@b.c")


def test_rich_text_hears_typing_but_not_set_text(controls):
    rich = controls.element(res("web_rich").editable())
    rich.type_text("!")
    logged(controls, "rich=Draft!")
    # Chromium replaces the text without an input event, so the page's own code does not know.
    rich.set_text("new")
    assert rich.text() == "new"
    logged(controls, "rich=Draft!")


def test_a_password_field_is_known_as_one(tap_device, controls):
    controls.element(hint("Password")).set_text("hunter2")
    logged(controls, "password=hunter2")
    field = next(n for n in tap_device.screen_snapshot().nodes if n.resource_name == "web_password")
    assert field.password


# --- state ----------------------------------------------------------------------------------------


def test_a_tick_reaches_the_page_but_its_state_is_not_reported(controls):
    agree = controls.element(res("web_agree"))
    agree.tap()
    logged(controls, "agree=true")
    # Chromium tells only screen readers; `checkable` is how to see that `checked` means nothing here.
    state = agree.snapshot()
    assert not state.checkable and not state.checked


def test_a_select_opens_a_native_list(tap_device, controls):
    controls.element(res("web_color")).tap()
    tap_device.screen.wait(text("Green")).visible()
    tap_device.screen.element(text("Green")).tap()
    logged(controls, "color=Green")
    # The page reports the field's label only.
    assert not controls.element(text("Green")).exists()


# --- content that changes -------------------------------------------------------------------------


def test_late_changed_and_removed_content_is_waited_for(changes):
    changes.element(res("web_load")).tap()
    changes.wait(res("web_late")).visible()
    assert changes.element(res("web_status")).text() == "Loaded"
    changes.element(res("web_late")).tap()
    logged(changes, "late")

    changes.element(text("Follow")).tap()
    changes.wait(text("Following")).visible()

    changes.element(res("web_remove")).tap()
    changes.wait(res("web_remove")).gone()


# --- scrolling ------------------------------------------------------------------------------------


def test_the_page_scrolls_to_a_row(long):
    row = res("web_row_40")
    assert not long.element(row).exists()
    long.element(text("Long")).scroll_until(row)
    long.element(row).tap()
    logged(long, "row 40")


@pytest.mark.parametrize("selector", [res("web_boxed_10"), text("Boxed 10"), res("web_boxed_10") | text("nothing")])
def test_a_row_scrolled_out_of_a_box_is_not_on_screen(tap_device, long, selector):
    # Chromium gives it bounds over the rows below the box; a tap there pressed "Row 6".
    row = long.element(selector)
    assert not row.exists()
    assert row.count() == 0
    with pytest.raises(CommandError) as error:
        row.tap()
    assert error.value.code is ErrorCode.NOT_FOUND
    assert "web_boxed_10" not in {n.resource_name for n in tap_device.screen_snapshot().nodes}
    assert long.element(res("web_log")).text() == "Log: nothing"


def test_a_box_in_the_page_scrolls_to_a_row(long):
    row = res("web_boxed_15")
    long.element(res("web_box")).scroll_until(row)
    long.element(row).tap()
    logged(long, "boxed 15")


# --- the limit: what is on top --------------------------------------------------------------------


def test_what_covers_an_element_inside_the_page_is_not_seen(changes):
    """Chromium reports no drawing order, so a tap reaches whatever the page draws on top."""
    covered = changes.element(res("web_covered"))
    assert covered.is_reachable()
    covered.tap()
    logged(changes, "cover")

    changes.element(res("web_open")).tap()
    changes.wait(res("web_confirm")).visible()
    changes.element(res("web_under_sheet")).tap()
    logged(changes, "backdrop")


def test_a_bar_first_in_the_document_is_tapped_over_the_rows_under_it(long):
    long.element(text("Long")).scroll_until(res("web_row_20"))
    long.element(res("web_menu")).tap()
    logged(long, "menu")
