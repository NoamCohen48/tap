"""Draw Tap contacts over exported video on the watcher host."""

from __future__ import annotations

import logging
import pathlib
import subprocess
import tempfile
from bisect import bisect_right

from tap_e2e.proto import event_log_pb2 as event_log

from .media import Mp4Writer, Parts, part_name

_PULSE_US = 300_000
_log = logging.getLogger(__name__)


def annotate(
    parts: Parts,
    events: list[tuple[str, event_log.LoggedEvent]],
    extend_tail: bool,
    budget: int,
) -> None:
    """Re-encode parts with visible taps, keeping the original on export failure."""
    for index, part in enumerate(parts.parts):
        origin = part.frames[0]
        times = [frame.received_monotonic_ns for frame in part.frames]
        end_us = part.duration_us
        taps = []
        for _, event in events:
            if event.clock_id != part.header.clock_id:
                continue
            for tap in event.video_taps:
                if not _matches(tap, part):
                    continue
                ns = tap.monotonic_ns
                if ns < times[0]:
                    continue
                if index + 1 < len(parts.parts):
                    next_part = parts.parts[index + 1]
                    if next_part.header.clock_id == part.header.clock_id and ns >= next_part.frames[0].received_monotonic_ns:
                        continue
                before = bisect_right(times, ns) - 1
                frame = part.frames[before]
                offset = frame.pts_us - origin.pts_us
                if before + 1 < len(times):
                    gap_ns = times[before + 1] - times[before]
                    gap_us = part.frames[before + 1].pts_us - frame.pts_us
                    offset += (ns - times[before]) * gap_us // gap_ns
                else:
                    offset += (ns - times[before]) // 1_000
                if offset >= part.duration_us and not (extend_tail and index == len(parts.parts) - 1):
                    continue
                taps.append((offset, tap))
                if extend_tail and index == len(parts.parts) - 1:
                    end_us = max(end_us, offset + _PULSE_US)
        if not taps:
            continue
        source = parts.directory / part_name(index)
        size = source.stat().st_size
        try:
            budget -= _render(source, part, taps, end_us, budget + size) - size
            part.annotated_duration_us = end_us
        except (OSError, subprocess.SubprocessError) as error:
            _log.warning("Saved %s without tap rings: %s", source.name, error)


def _matches(tap: event_log.VideoTap, part: Mp4Writer) -> bool:
    width, height = part.header.width, part.header.height
    return (
        tap.display_width > 0
        and tap.display_height > 0
        and 0 <= tap.x_fraction <= 1
        and 0 <= tap.y_fraction <= 1
        # The encoder may round its scaled dimensions to an alignment boundary.
        and abs(tap.display_width / tap.display_height / (width / height) - 1) < 0.05
    )


def _render(
    source: pathlib.Path,
    part: Mp4Writer,
    taps: list[tuple[int, event_log.VideoTap]],
    end_us: int,
    max_bytes: int,
) -> int:
    width, height = part.header.width, part.header.height
    radius = max(4, round(min(width, height) * 0.023))
    handle = round(radius * 0.5523)
    diameter = 2 * radius
    near, far = radius - handle, radius + handle
    circle = (
        f"m {radius} 0 b {far} 0 {diameter} {near} {diameter} {radius} "
        f"{diameter} {far} {far} {diameter} {radius} {diameter} {near} {diameter} 0 {far} 0 {radius} "
        f"0 {near} {near} 0 {radius} 0"
    )
    lines = [
        "[Script Info]", "ScriptType: v4.00+", f"PlayResX: {width}", f"PlayResY: {height}",
        "ScaledBorderAndShadow: yes", "[V4+ Styles]",
        "Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, "
        "BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, "
        "BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding",
        "Style: Tap,sans-serif,20,&HFF000000,&HFF000000,&H00FCD34F,&HFF000000,0,0,0,0,100,100,0,0,1,0,0,5,0,0,0,1",
        "[Events]", "Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text",
    ]
    for offset, tap in taps:
        x, y = round(width * tap.x_fraction), round(height * tap.y_fraction)
        border = max(1, round(radius * 0.2))
        lines.append(
            f"Dialogue: 0,{_time(offset)},{_time(offset + _PULSE_US)},Tap,,0,0,0,,"
            rf"{{\an5\pos({x},{y})\bord{border}\t(0,300,\fscx155\fscy155\3a&HFF&)\p1}}{circle}"
        )
    with tempfile.TemporaryDirectory(dir=source.parent) as tmp:
        directory = pathlib.Path(tmp)
        (directory / "taps.ass").write_text("\n".join(lines) + "\n", encoding="ascii")
        output = directory / "annotated.mp4"
        padding = (end_us - part.duration_us) / 1e6 + 0.1
        with (directory / "ffmpeg.log").open("w+b") as errors:
            result = subprocess.run(
                [
                    "ffmpeg", "-nostdin", "-v", "error", "-i", str(source.absolute()),
                    "-vf", f"fps=30,tpad=stop_mode=clone:stop_duration={padding:.6f},ass=taps.ass",
                    "-c:v", "libx264", "-preset", "veryfast", "-crf", "22", "-pix_fmt", "yuv420p",
                    "-t", f"{end_us / 1e6:.6f}", "-fs", str(max_bytes + 1024 * 1024), output.name,
                ],
                cwd=directory,
                stderr=errors,
                timeout=max(90, min(300, end_us / 1e6 * 3)),
            )
            if result.returncode:
                errors.seek(max(0, errors.tell() - 512))
                raise OSError(errors.read().decode(errors="replace").strip() or "FFmpeg failed")
        size = output.stat().st_size
        if not 0 < size <= max_bytes:
            raise OSError("annotated video exceeds the available recording space")
        output.replace(source)
        return size


def _time(us: int) -> str:
    cs = us // 10_000
    return f"{cs // 360_000}:{cs // 6_000 % 60:02}:{cs // 100 % 60:02}.{cs % 100:02}"
