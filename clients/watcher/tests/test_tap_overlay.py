"""Tap annotations make a temporary ring even when the device screen is static."""

from __future__ import annotations

import shutil

import av
import pytest
from fakes import encoded
from tap_e2e.proto import event_log_pb2 as event_log

from tap_watcher.media import Parts
from tap_watcher.tap_overlay import annotate


@pytest.mark.skipif(shutil.which("ffmpeg") is None, reason="FFmpeg is optional")
def test_burns_ring_into_static_video(tmp_path):
    header, frames = encoded([0, 1_000_000], width=128, height=192)
    parts = Parts(tmp_path)
    for frame in frames:
        parts.add(header, frame)
    parts.close()
    event = event_log.LoggedEvent(
        clock_id=header.clock_id,
        video_taps=[
            event_log.VideoTap(
                x_fraction=0.3, y_fraction=0.65, display_width=128,
                display_height=192, monotonic_ns=400_000_000,
            ),
        ],
    )
    annotate(parts, [("", event)], extend_tail=False, budget=1_000_000)
    with av.open(str(tmp_path / "video-1.mp4")) as video:
        marked = []
        for frame in video.decode(video=0):
            rgb = frame.reformat(format="rgb24").planes[0]
            pixels = bytes(rgb)
            if any(
                pixels[offset + 1] - pixels[offset] > 25
                and pixels[offset + 2] - pixels[offset] > 25
                for y in range(114, 136)
                for offset in range(y * rgb.line_size + 27 * 3, y * rgb.line_size + 50 * 3, 3)
            ):
                marked.append(float(frame.time))
    assert marked
    assert all(0.36 <= second <= 0.73 for second in marked)
