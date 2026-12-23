"""The shop of the fixture app, on the emulator named in TAP_SERIALS."""

from __future__ import annotations

import os
import pathlib

import pytest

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

needs_emulator = pytest.mark.skipif(
    not EMULATORS, reason="device test: name an emulator in TAP_SERIALS to run it"
)
