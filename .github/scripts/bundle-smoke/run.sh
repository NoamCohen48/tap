#!/usr/bin/env bash
# Install a release zip as a user would and drive an attached device with it: a test must pass,
# and a failing copy of it must leave its artifacts.
#
#   run.sh BUNDLE_ZIP FIXTURE_APK SERIAL
set -euo pipefail

bundle_zip="$(realpath "$1")"
fixture_apk="$(realpath "$2")"
serial="$3"
test_file="$(realpath "$(dirname "$0")/test_bundle.py")"
bundle_name="$(basename "$bundle_zip" .zip)"
unzip -q "$bundle_zip" -d build/bundle-smoke
cd "build/bundle-smoke/$bundle_name"

./install.sh --prefix "$PWD/install" --venv "$PWD/.venv"
export PATH="$PWD/install/bin:$PATH"
export TAP_STATE_DIR="$PWD/.tap"
export TAP_SERIALS="$serial"

# Uploaded when the job fails. The state directory itself is not: it holds the server's token.
mkdir smoke-logs
finish() {
  tap logs --tail 10000 > smoke-logs/server.txt 2>&1 || true
  adb -s "$serial" logcat -d -b main,system,crash > smoke-logs/logcat.txt 2>&1 || true
  tap stop
}
trap finish EXIT
tap start
tap status

# A home screen that froze while the emulator booted leaves its "isn't responding" dialog over the app
# under test. The setting only stops later ones; ending the launcher takes this one away.
adb -s "$serial" shell settings put global hide_error_dialogs 1
home="$(adb -s "$serial" shell cmd package resolve-activity --brief \
  -a android.intent.action.MAIN -c android.intent.category.HOME | tail -n 1 | cut -d/ -f1)"
adb -s "$serial" shell am force-stop "$home"
adb -s "$serial" shell input keyevent KEYCODE_WAKEUP
adb -s "$serial" shell wm dismiss-keyguard
adb -s "$serial" install -r "$fixture_apk"
.venv/bin/python -m pip install pytest
# Copied out of the checkout, so pytest takes no configuration or code from the repository.
mkdir smoke-tests
cp "$test_file" smoke-tests/test_bundle.py
.venv/bin/python -m pytest -q --rootdir "$PWD" smoke-tests/test_bundle.py

# Fail after successful device actions so setup errors cannot satisfy this check. Its artifacts
# get their own directory so the passing run cannot satisfy it either.
cp "$test_file" smoke-tests/test_intentional_failure.py
printf '\n    assert False, "intentional bundle failure"\n' >> smoke-tests/test_intentional_failure.py
artifacts=tap-artifacts/intentional-failure
status=0
TAP_ARTIFACTS="$artifacts" .venv/bin/python -m pytest -q --rootdir "$PWD" \
  smoke-tests/test_intentional_failure.py > smoke-logs/intentional-failure.txt || status=$?
cat smoke-logs/intentional-failure.txt
test "$status" -eq 1
grep -F 'AssertionError: intentional bundle failure' smoke-logs/intentional-failure.txt
test -n "$(find "$artifacts" -name 'screenshot.png' -size +0c -print -quit)"
test -n "$(find "$artifacts" -name 'hierarchy.xml' -size +0c -print -quit)"
