# pyright: reportMissingImports=false
"""Steps right after an input, on pages that change in ways that make a test act too early.

``PageChangeActivity`` says what each case does. A driver that waits less after an input has to
keep these: a tap must never land on the page before, nor be lost on a page that is not ready.
"""

import time

import pytest  # type: ignore[import-not-found]
from conftest import launch
from tap_e2e import CONTAINS, res, text

SWAPPED_LATE = ["plain", "spinner", "redraw", "recount", "clock", "kept"]
READY_LATE = ["disabled", "deaf", "debounce", "pushed"]


def start(device, case, delay):
    app = launch(device, ".PageChangeActivity", {"case": case, "delay": delay})
    app.wait(res("pages_first")).visible()
    # Longer than the idle wait, so that nothing of the launch hides what the first tap does.
    time.sleep(0.6)
    return app


@pytest.mark.parametrize(
    "case, delay, wait",
    [(case, 200, wait) for case in SWAPPED_LATE for wait in (False, True)] + [(case, 400, False) for case in READY_LATE],
)
def test_the_step_after_a_tap_reaches_the_next_page(tap_device, case, delay, wait):
    app = start(tap_device, case, delay)
    # Both pages have this button; `recount` gives it another number and no id.
    button = text("Next", CONTAINS) if case == "recount" else res("pages_next")

    app.element(res("pages_go")).tap()
    if wait:
        app.wait(button).visible()
    app.element(button).tap()

    assert app.element(res("pages_log")).text() == "Log: next on the second page"


@pytest.mark.parametrize("case", ["plain", "redraw"])
def test_a_title_both_pages_have_is_waited_for_on_the_next_page(tap_device, case):
    app = start(tap_device, case, 200)

    app.element(res("pages_go")).tap()
    app.wait(text("Checkout")).visible()

    assert app.element(res("pages_second")).exists()


def test_a_button_that_came_just_before_the_tap_is_not_the_next_page(tap_device):
    app = start(tap_device, "offer", 300)

    app.element(res("pages_go")).tap()
    app.wait(res("pages_confirm")).visible()
    app.element(res("pages_confirm")).tap()

    assert app.element(res("pages_log")).text() == "Log: confirm on the second page"


def test_text_typed_right_after_a_tap_is_not_overwritten_by_the_page(tap_device):
    app = start(tap_device, "filled", 400)
    field = app.element(res("pages_field"))

    app.element(res("pages_go")).tap()
    field.set_text("mine")
    time.sleep(0.6)

    assert field.text() == "mine"


def test_a_status_is_read_once_it_stopped_changing(tap_device):
    app = start(tap_device, "status", 400)

    app.element(res("pages_go")).tap()

    assert app.element(res("pages_status")).text() == "Status: Saved"
