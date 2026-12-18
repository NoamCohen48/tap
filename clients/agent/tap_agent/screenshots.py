"""Render labels from the snapshot carried by a captured PNG."""

from __future__ import annotations

from dataclasses import dataclass
from io import BytesIO
from pathlib import Path

from PIL import Image, ImageDraw, UnidentifiedImageError
from tap_e2e import Bounds, Screenshot, TapError

from . import render
from .output import json_value


@dataclass(frozen=True)
class RefMark:
    ref: str
    bounds: Bounds
    """The clipped rectangle in output image pixels, with exclusive right and bottom."""


@dataclass(frozen=True)
class ScreenshotExport:
    """Captured PNG and geometry alongside the image selected for output."""

    source: Screenshot
    image: Screenshot
    marks: tuple[RefMark, ...] = ()
    path: Path | None = None

    def metadata(self) -> dict:
        geometry = self.source.geometry
        snapshot = self.source.snapshot
        result = {"path": str(self.path) if self.path is not None else None,
                  "width": self.image.width, "height": self.image.height}
        if geometry is not None:
            result["geometry"] = json_value(geometry)
        if snapshot is not None:
            result["snapshot_id"] = snapshot.snapshot_id
            result["refs"] = json_value(self.marks)
        if geometry is not None and geometry.target_bounds is not None:
            result["clipped"] = geometry.region != geometry.target_bounds
        return result

    def text(self) -> str:
        lines = [str(self.path)] if self.path is not None else []
        snapshot = self.source.snapshot
        if snapshot is not None:
            marked = {mark.ref for mark in self.marks}
            lines.extend(render.node_line(node) for node in snapshot.nodes if node.ref in marked)
        geometry = self.source.geometry
        if geometry is not None and geometry.target_bounds is not None and geometry.region != geometry.target_bounds:
            lines.append("Warning: the target was cropped to its visible bounds.")
        return "\n".join(lines)


def overlay(shot: Screenshot) -> ScreenshotExport:
    snapshot = shot.snapshot
    if snapshot is None:
        raise TapError("invalid screenshot frame: matching snapshot is missing")
    try:
        with Image.open(BytesIO(shot.bytes), formats=("PNG",)) as original:
            image = original.convert("RGBA")
    except (UnidentifiedImageError, OSError, ValueError, Image.DecompressionBombError) as error:
        raise TapError("invalid screenshot frame: could not decode the PNG") from error

    marks = []
    draw = ImageDraw.Draw(image)
    for node in snapshot.nodes:
        if not node.interactive or not node.ref:
            continue
        bounds = node.bounds
        # Bounds and the full PNG are already in the same display orientation.
        box = Bounds(max(0, bounds.left), max(0, bounds.top),
                     min(image.width, bounds.right), min(image.height, bounds.bottom))
        if box.width <= 0 or box.height <= 0:
            continue
        draw.rectangle((box.left, box.top, box.right - 1, box.bottom - 1), outline="#ed334f", width=2)
        marks.append(RefMark(node.ref, box))

    # Paint labels after every outline. Try each corner to keep nearby labels legible.
    labels: list[Bounds] = []
    for mark in marks:
        text = f"@{mark.ref}"
        _, top, right, bottom = draw.textbbox((0, 0), text)
        width, height = right + 6, bottom - top + 4
        box = mark.bounds
        corners = ((box.left, box.top), (box.right - width, box.top),
                   (box.left, box.bottom - height), (box.right - width, box.bottom - height))
        for left, upper in corners:
            x = max(0, min(left, image.width - width))
            y = max(0, min(upper, image.height - height))
            badge = Bounds(x, y, x + width, y + height)
            if all(badge.right <= b.left or badge.left >= b.right or
                   badge.bottom <= b.top or badge.top >= b.bottom for b in labels):
                break
        labels.append(badge)
        draw.rectangle((badge.left, badge.top, badge.right - 1, badge.bottom - 1), fill="#ffe36e")
        draw.text((badge.left + 3, badge.top + 2 - top), text, fill="#161616")

    data = BytesIO()
    image.save(data, format="PNG")
    return ScreenshotExport(shot, Screenshot(data.getvalue(), shot.format, shot.width, shot.height,
                                             geometry=shot.geometry, snapshot=snapshot), tuple(marks))
