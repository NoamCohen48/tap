#!/usr/bin/env bash
# Installs the tap-daemon wheel given as $1 in a new environment, with the Python client, and
# checks that `tap` runs and that the client finds it with nothing on PATH.
set -euo pipefail
wheel=$1
# Without symlinks, as the client reports its path: on macOS the temporary directory is behind one.
work=$(cd "$(mktemp -d)" && pwd -P)
trap 'rm -rf "$work"' EXIT
python3 -m venv "$work/venv"
"$work/venv/bin/python" -m pip install --quiet "$wheel" "${CLIENT:-clients/python}[daemon]"
"$work/venv/bin/tap" version
found=$(env -u TAP_BIN PATH=/usr/bin:/bin "$work/venv/bin/python" -c \
  'from tap_e2e.client import find_binary; print(find_binary())')
case "$found" in
  "$work"/venv/*/tap_daemon/bin/tap) "$found" version ;;
  *) echo "tap-e2e found '$found', not the packaged server"; exit 1 ;;
esac
