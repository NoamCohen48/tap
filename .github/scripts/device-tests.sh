#!/usr/bin/env bash
# One CI device lane, run inside reactivecircus/android-emulator-runner. That action runs each
# line of its `script` as a separate `sh -c`, so exports and line continuations do not carry
# over; everything lives here instead.
#
# LANE picks what runs:
#   smoke   on every PR and merge: hierarchy parity, the core Kotlin and Python tests, both smokes
#   kotlin  full run, first emulator: the whole Kotlin sample suite
#   python  full run, second emulator: parity, the whole Python sample suite, both smokes
#
# One serial (emulator-5554), so the two-device tests are skipped. Each suite starts the daemon
# (tap.manageDaemon / TAP_MANAGE_DAEMON) and stops it after its last test; the agent and
# studio smokes start and stop their own.
set -euo pipefail

SERIAL=emulator-5554
KOTLIN_TESTS=()
# The unit tests have their own CI job: only the device tests run here.
PYTHON_TESTS=(clients/python/tests --ignore=clients/python/tests/unit)
case "${LANE:?set LANE to smoke, kotlin or python}" in
  smoke)
    for name in MainScreenTest LifecycleTest DeviceReuseTest; do
      KOTLIN_TESTS+=(--tests "*.$name")
    done
    PYTHON_TESTS=(clients/python/tests/test_{main_screen,lifecycle,async_smoke}.py)
    ;;
  kotlin | python) ;;
  *) echo "unknown LANE: $LANE" >&2; exit 1 ;;
esac

adb -s "$SERIAL" wait-for-device
# The emulator's own view of a failure (ANRs, a launch that never draws): a large log buffer,
# dumped with the activity state into the uploaded artifacts however the lane ends.
adb -s "$SERIAL" logcat -G 16M || true
dump_device_state() {
  mkdir -p build/device-logs
  adb -s "$SERIAL" logcat -d -b main,system,crash,events >build/device-logs/logcat.txt 2>&1 || true
  adb -s "$SERIAL" shell dumpsys activity activities >build/device-logs/activities.txt 2>&1 || true
}
trap dump_device_state EXIT
# A 2-vCPU swiftshader emulator throws "Process system isn't responding" ANR dialogs (package
# android) over the AUT, which then never owns the focused window.
adb -s "$SERIAL" shell settings put global hide_error_dialogs 1
for scale in window_animation_scale transition_animation_scale animator_duration_scale; do
  adb -s "$SERIAL" shell settings put global "$scale" 0
done
adb -s "$SERIAL" shell input keyevent KEYCODE_WAKEUP
adb -s "$SERIAL" shell wm dismiss-keyguard
adb -s "$SERIAL" shell dumpsys window | grep -E 'mCurrentFocus|mFocusedApp' || true

adb -s "$SERIAL" install -r fixture-app/build/outputs/apk/debug/fixture-app-debug.apk

if [ "$LANE" != kotlin ]; then
  echo "::group::Diagnostic hierarchy parity"
  ANDROID_SERIAL="$SERIAL" ./gradlew :device:driver:core:connectedDebugAndroidTest
  echo "::endgroup::"
fi

if [ "$LANE" != python ]; then
  echo "::group::Kotlin sample suite"
  ./gradlew :samples:fixture-tests:test -Ptap.serials="$SERIAL" "${KOTLIN_TESTS[@]}"
  echo "::endgroup::"
fi

[ "$LANE" != kotlin ] || exit 0

export TAP_BIN="$PWD/host/daemon/build/install/tap/bin/tap"

echo "::group::Python sample suite"
TAP_MANAGE_DAEMON=1 TAP_SERIALS="$SERIAL" python -m pytest -q "${PYTHON_TESTS[@]}"
echo "::endgroup::"

echo "::group::tap-agent smoke"
SERIAL="$SERIAL" .github/scripts/agent-smoke.sh
echo "::endgroup::"

echo "::group::tap-studio smoke"
SERIAL="$SERIAL" python .github/scripts/studio_smoke.py
echo "::endgroup::"
