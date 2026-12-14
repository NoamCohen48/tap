#!/usr/bin/env bash
# Run the bundled example using only the release zip and an attached emulator.
set -euo pipefail

bundle_zip="$(realpath "$1")"
bundle_name="$(basename "$bundle_zip" .zip)"
unzip -q "$bundle_zip" -d build/quickstart
cd "build/quickstart/$bundle_name"

./install.sh --prefix "$PWD/install" --venv "$PWD/.venv"
export PATH="$PWD/install/bin:$PATH"
export TAP_STATE_DIR="$PWD/.tap"
tap start
trap 'tap stop' EXIT
tap status

export TAP_SERIALS=emulator-5554
adb -s "$TAP_SERIALS" shell settings put global hide_error_dialogs 1
adb -s "$TAP_SERIALS" shell input keyevent KEYCODE_WAKEUP
adb -s "$TAP_SERIALS" shell wm dismiss-keyguard
adb -s "$TAP_SERIALS" install -r quickstart/fixture-app-debug.apk
.venv/bin/python -m pip install pytest
.venv/bin/python -m pytest -q quickstart/test_first_tap.py

# Fail after successful device actions so setup errors cannot satisfy this check.
cp quickstart/test_first_tap.py quickstart/test_intentional_failure.py
printf '\n    assert False, "intentional quickstart failure"\n' >> quickstart/test_intentional_failure.py
status=0
.venv/bin/python -m pytest -q quickstart/test_intentional_failure.py > quickstart-failure.log || status=$?
cat quickstart-failure.log
test "$status" -eq 1
grep -F 'AssertionError: intentional quickstart failure' quickstart-failure.log
test -n "$(find tap-artifacts -name 'screenshot.png' -size +0c -print -quit)"
test -n "$(find tap-artifacts -name 'hierarchy.xml' -size +0c -print -quit)"
