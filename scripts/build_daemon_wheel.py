#!/usr/bin/env python3
"""Pack a native `tap` executable into the `tap-daemon` wheel of its platform.

    python scripts/build_daemon_wheel.py --binary host/daemon/build/native/nativeCompile/tap --out dist

The platform tag comes from the executable itself: the newest glibc symbol version a Linux one
needs, the minimum macOS version of a Mach-O one. pip then refuses it where it could not start.
Standard library only; the version is `tap.version`.
"""
from __future__ import annotations

import argparse
import base64
import hashlib
import pathlib
import re
import runpy
import struct
import zipfile

ROOT = pathlib.Path(__file__).resolve().parents[1]
PACKAGE = ROOT / "packaging/daemon"
versions = runpy.run_path(str(ROOT / ".github/scripts/release_version.py"))

METADATA = """\
Metadata-Version: 2.1
Name: tap-daemon
Version: {version}
Summary: The Tap Android E2E server as a native executable
License: Apache-2.0
Project-URL: Homepage, https://github.com/NoamCohen48/tap
Project-URL: Documentation, https://noamcohen48.github.io/tap/
Classifier: Development Status :: 3 - Alpha
Classifier: License :: OSI Approved :: Apache Software License
Requires-Python: >=3.10
Description-Content-Type: text/markdown

"""
LC_BUILD_VERSION = 0x32


def platform_tag(binary: bytes) -> str:
    """The wheel platform tag of an x86-64 ELF or an arm64 Mach-O executable."""
    if binary[:4] == b"\x7fELF":
        if binary[4] != 2 or struct.unpack_from("<H", binary, 18)[0] != 62:
            raise ValueError("the Linux executable is not x86-64")
        # Version names are in the dynamic string table as they are.
        needed = [int(minor) for minor in re.findall(rb"\0GLIBC_2\.(\d+)(?=[\0.])", binary)]
        if not needed:
            raise ValueError("the Linux executable names no glibc version")
        return f"manylinux_2_{max(needed)}_x86_64"
    if binary[:4] == b"\xcf\xfa\xed\xfe":
        cpu, _, _, commands = struct.unpack_from("<4I", binary, 4)
        if cpu != 0x0100000C:
            raise ValueError("the macOS executable is not arm64")
        at = 32
        for _ in range(commands):
            command, size = struct.unpack_from("<2I", binary, at)
            if command == LC_BUILD_VERSION:
                minimum = struct.unpack_from("<I", binary, at + 12)[0]
                major, minor = minimum >> 16, minimum >> 8 & 0xFF
                # From macOS 11 on, pip knows only the .0 of each major version: round up.
                return f"macosx_{major + (1 if minor else 0)}_0_arm64"
            at += size
        raise ValueError("the macOS executable names no minimum macOS version")
    raise ValueError("not a Linux or macOS executable")


def build(executable: pathlib.Path, out: pathlib.Path, version: str) -> pathlib.Path:
    content = executable.read_bytes()
    tag = f"py3-none-{platform_tag(content)}"
    info = f"tap_daemon-{version}.dist-info"
    files: dict[str, bytes] = {
        path.relative_to(PACKAGE).as_posix(): path.read_bytes()
        for path in sorted((PACKAGE / "tap_daemon").iterdir())
        if path.is_file()
    }
    files["tap_daemon/bin/tap"] = content
    files[f"{info}/METADATA"] = METADATA.format(version=version).encode() + (PACKAGE / "README.md").read_bytes()
    files[f"{info}/WHEEL"] = f"Wheel-Version: 1.0\nGenerator: tap\nRoot-Is-Purelib: false\nTag: {tag}\n".encode()
    files[f"{info}/entry_points.txt"] = b"[console_scripts]\ntap = tap_daemon:main\n"
    files[f"{info}/licenses/LICENSE"] = (ROOT / "LICENSE").read_bytes()
    record = f"{info}/RECORD"
    lines = []
    for name, data in files.items():
        digest = base64.urlsafe_b64encode(hashlib.sha256(data).digest()).rstrip(b"=").decode()
        lines.append(f"{name},sha256={digest},{len(data)}\n")
    files[record] = ("".join(lines) + f"{record},,\n").encode()

    out.mkdir(parents=True, exist_ok=True)
    wheel = out / f"tap_daemon-{version}-{tag}.whl"
    with zipfile.ZipFile(wheel, "w", zipfile.ZIP_DEFLATED) as zipped:
        for name, data in files.items():
            # A fixed time: the same executable makes the same wheel.
            entry = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            entry.compress_type = zipfile.ZIP_DEFLATED
            # Installers keep the executable bit.
            entry.external_attr = (0o100755 if name == "tap_daemon/bin/tap" else 0o100644) << 16
            zipped.writestr(entry, data)
    return wheel


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--binary", type=pathlib.Path, required=True)
    parser.add_argument("--out", type=pathlib.Path, required=True)
    args = parser.parse_args()
    print(build(args.binary, args.out, versions["python_version"](versions["committed_version"]())))


if __name__ == "__main__":
    main()
