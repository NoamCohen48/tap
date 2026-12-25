from __future__ import annotations

import pathlib
import sys

import pytest

sys.path.insert(0, str(pathlib.Path(__file__).parent))

from fakes import TOKEN, FakeDaemon  # noqa: E402

PAGES = """\
from tap_e2e import res


def apply_voucher(app, code):
    app.element(res("voucher")).set_text(code)
    app.element(res("apply")).tap()
"""

CHECKOUT = """\
import pytest
from tap_e2e import res, text

from pages import apply_voucher


def test_checkout(tap_device):
    app = tap_device.app("com.example.shop")
    app.cold_launch()
    apply_voucher(app, "WINTER")
    app.element(res("pay")).tap()
    app.wait(text("Paid"), timeout=1).visible()


def test_expired_voucher(tap_device):
    app = tap_device.app("com.example.shop")
    app.cold_launch()
    apply_voucher(app, "SUMMER")
    app.element(res("pay")).tap()
    app.wait(text("Paid"), timeout=1).visible()


class TestPlain:
    @pytest.mark.parametrize("n", [1, 2])
    def test_no_device(self, n):
        assert n > 0
"""


@pytest.fixture
def shop_project(tmp_path: pathlib.Path) -> pathlib.Path:
    root = tmp_path / "shop-tests"
    (root / "tests").mkdir(parents=True)
    (root / "pytest.ini").write_text("[pytest]\npythonpath = tests\n")
    (root / "tests" / "pages.py").write_text(PAGES)
    (root / "tests" / "test_checkout.py").write_text(CHECKOUT)
    return root


@pytest.fixture
def daemon(monkeypatch: pytest.MonkeyPatch, tmp_path: pathlib.Path):
    fake = FakeDaemon()
    environment = {
        "TAP_SERVER": fake.address, "TAP_TOKEN": TOKEN, "TAP_APP_DEATHS": "off", "TAP_REPORT": "off",
        "TAP_SERIALS": "phone-1", "TAP_STATE_DIR": str(tmp_path / "state"),
    }
    for name, value in environment.items():
        monkeypatch.setenv(name, value)
    for name in ("TAP_SCREENS", "TAP_CAPTURE", "PYTEST_ADDOPTS", "VIRTUAL_ENV"):
        monkeypatch.delenv(name, raising=False)
    yield fake
    fake.close()
