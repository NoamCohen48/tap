import base64
import hashlib
import json
from io import BytesIO

import grpc
import pytest
from mcp import Client
from PIL import Image

from tap_agent import AgentError
from tap_agent.cli import main
from tap_agent.mcp_server import create_server
from tap_e2e import proto as pb, text

from .conftest import TOKEN, fake_daemon


def png(image):
    output = BytesIO()
    image.save(output, format="PNG")
    return output.getvalue()


def response(image, *, region=(0, 0, 120, 70), target=None, snapshot=None):
    data = png(image)

    def bounds(box):
        return pb.Bounds(**dict(zip(("left", "top", "right", "bottom"), box)))

    return pb.ScreenshotResponse(
        image=data, sha256=hashlib.sha256(data).hexdigest(),
        geometry=pb.ScreenshotGeometry(
            display_width=120, display_height=70, rotation=3, region=bounds(region),
            target_bounds=bounds(target) if target is not None else None,
        ),
        snapshot=snapshot,
    )


def test_cli_crop_forwards_ref_selector_and_reports_clipping(fake, agent, monkeypatch, tmp_path, capsys):
    monkeypatch.setenv("TAP_SERVER", fake.address)
    monkeypatch.setenv("TAP_TOKEN", TOKEN)
    agent.attach("emulator-5554")
    selector = text("Save").to_proto()
    fake.devices.refs["e15"] = selector
    cropped = png(Image.new("RGB", (30, 20), "blue"))
    fake.devices.screenshot_responder = lambda request, context: response(
        Image.new("RGB", (30, 20), "blue"), region=(0, 10, 30, 30), target=(-10, 10, 30, 30),
    )
    path = tmp_path / "crop.png"
    assert main(["screenshot", "--crop-on", "@e15", "-o", str(path), "--json"]) == 0
    assert len(fake.devices.screenshot_requests) == 1
    assert fake.devices.screenshot_requests[0].element == selector
    assert not fake.devices.snapshot_requests
    assert path.read_bytes() == cropped
    result = json.loads(capsys.readouterr().out)
    assert result["width"] == 30 and result["height"] == 20
    assert result["clipped"] is True
    assert result["geometry"]["region"] == {"left": 0, "top": 10, "right": 30, "bottom": 30}
    assert result["geometry"]["rotation"] == 3


@pytest.mark.anyio
async def test_mcp_overlay_uses_only_matching_refs_and_current_orientation_pixels(fake, agent):
    agent.attach("emulator-5554")
    fake.devices.snapshot = pb.ScreenSnapshotResponse(snapshot_id=99, nodes=[pb.ScreenNode(ref="e99", interactive=True)])
    snapshot = pb.ScreenSnapshotResponse(
        snapshot_id=15, display_width=120, display_height=70, rotation=3,
        nodes=[
            pb.ScreenNode(ref="e2", interactive=True, text="Save",
                          bounds=pb.Bounds(left=85, top=10, right=125, bottom=60)),
            pb.ScreenNode(ref="e3", interactive=True, bounds=pb.Bounds(left=130, top=10, right=140, bottom=60)),
            pb.ScreenNode(ref="e4", bounds=pb.Bounds(left=5, top=5, right=60, bottom=50)),
        ],
    )
    original = Image.new("RGBA", (120, 70), (255, 255, 255, 192))
    fake.devices.screenshot_responder = lambda request, context: response(original, snapshot=snapshot)
    async with Client(create_server(lambda _: agent, every_tool=True), mode="legacy") as client:
        result = await client.call_tool("screenshot", {"overlay_refs": True, "save": False})
    assert not result.is_error
    assert fake.devices.screenshot_requests[0].include_snapshot
    assert not fake.devices.snapshot_requests
    assert not agent.out_dir.exists()
    assert "@e2" in result.content[1].text and "@e99" not in result.content[1].text
    assert result.structured_content["snapshot_id"] == 15
    assert result.structured_content["refs"] == [
        {"ref": "e2", "bounds": {"left": 85, "top": 10, "right": 120, "bottom": 60}},
    ]
    with Image.open(BytesIO(base64.b64decode(result.content[0].data))) as labeled:
        assert labeled.size == (120, 70)
        assert labeled.getpixel((119, 59)) == (237, 51, 79, 255)
        assert labeled.getpixel((85, 40)) == (237, 51, 79, 255)
        assert labeled.getpixel((84, 40)) == (255, 255, 255, 192)
        assert labeled.getpixel((5, 5)) == (255, 255, 255, 192)
        assert labeled.getpixel((85, 10)) == (255, 227, 110, 255)


@pytest.mark.parametrize("error", ["NOT_FOUND", "AMBIGUOUS", "INVALID_SCREENSHOT_FRAME"])
def test_crop_rejection_creates_no_file(fake, agent, tmp_path, error):
    agent.attach("emulator-5554")

    def reject(request, context):
        fake_daemon.fail(context, grpc.StatusCode.FAILED_PRECONDITION, pb.FAILURE_REASON_DRIVER_COMMAND, error)

    fake.devices.screenshot_responder = reject
    destination = tmp_path / "rejected.png"
    with pytest.raises(AgentError, match=error):
        agent.screenshot_export(out=destination, crop_on="text=Save")
    assert len(fake.devices.screenshot_requests) == 1
    assert not destination.exists()


def test_a_screenshot_never_replaces_a_file(fake, agent, tmp_path):
    agent.attach("emulator-5554")
    taken = tmp_path / "notes.png"
    taken.write_text("mine")
    with pytest.raises(AgentError, match="already exists"):
        agent.screenshot(out=taken)
    assert taken.read_text() == "mine" and not fake.devices.screenshot_requests


def test_invalid_pair_and_conflicting_modes_are_refused(fake, agent):
    agent.attach("emulator-5554")
    with pytest.raises(AgentError, match="choose either"):
        agent.screenshot_export(crop_on="text=Save", overlay_refs=True)
    assert not fake.devices.screenshot_requests
    with pytest.raises(AgentError, match="geometry is missing"):
        agent.screenshot_export(overlay_refs=True)
    fake.devices.screenshot_responder = lambda request, context: response(
        Image.new("RGB", (120, 70)),
        snapshot=pb.ScreenSnapshotResponse(display_width=120, display_height=70, rotation=1),
    )
    with pytest.raises(AgentError, match="invalid screenshot frame"):
        agent.screenshot_export(overlay_refs=True)
    assert not agent.out_dir.exists()
