#!/usr/bin/env bash
# Checks that the native server given as $1 works on a Linux machine that has just booted. The image is built
# on a machine that was up for minutes, so a clock value kept from the build only shows where uptime is lower.
#
# Runs in a time namespace whose uptime is 10 s: as root on CI, else in a user namespace.
set -euo pipefail
tap=$(realpath "$1")
if [ -z "${AFTER_BOOT:-}" ]; then
  shift_s=$((10 - $(cut -d. -f1 /proc/uptime)))
  as=(unshare --user --map-current-user)
  if [ "${CI:-}" = true ]; then as=(sudo --preserve-env=PATH unshare); fi
  exec "${as[@]}" --time --fork --monotonic "$shift_s" --boottime "$shift_s" \
    env AFTER_BOOT=1 bash "$(realpath "$0")" "$tap"
fi

TAP_STATE_DIR=$(mktemp -d)
export TAP_STATE_DIR
finish() {
  # `tap stop` cannot end the server either when the client is what is broken.
  find "$TAP_STATE_DIR" -maxdepth 2 -name daemon.json | while read -r descriptor; do
    kill "$(sed -E 's/.*"pid":([0-9]+).*/\1/' "$descriptor")" || true
  done
  rm -rf "$TAP_STATE_DIR"
}
trap finish EXIT
echo "uptime here: $(cut -d. -f1 /proc/uptime) s"
"$tap" start
"$tap" status
"$tap" sessions
"$tap" stop
test -z "$(find "$TAP_STATE_DIR" -maxdepth 2 -name daemon.json)"
