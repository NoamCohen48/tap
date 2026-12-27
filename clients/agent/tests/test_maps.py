"""`map`: an app's screens and the ways between them, as answers for an agent."""
import datetime
import re
import time

import pytest
from mcp import Client

from tap_agent import AgentError
from tap_agent.cli import main
from tap_agent.mcp_server import create_server
from tap_e2e.proto import app_map_pb2 as pb

from .conftest import TOKEN

DAY = 86_400_000


def arrow(start: str, to: str, operation: str, target: str = "", **fields) -> pb.MapArrow:
    return pb.MapArrow(from_screen_id=start, to_screen_id=to, action=pb.MapAction(operation=operation, target=target), **fields)


OPEN_CART = arrow("s1", "s2", "tap", "Basket", passages=[pb.MapPassage(lane_id="l2")])


def shop(name: str = "shop") -> pb.AppMap:
    now = round(time.time() * 1000)
    return pb.AppMap(
        name=name, package_name="com.shop",
        screens=[
            pb.MapScreen(id="s1", name="Home", exits=[pb.MapExit(package_name="com.browser", times=2)]),
            pb.MapScreen(id="s2", name="Cart", states=[
                pb.MapState(id="s2/1", signs=[pb.MapSign(summary="says “No such coupon”")], causes=[
                    pb.MapStateCause(from_screen_id="s2", action=pb.MapAction(operation="tap", target="Apply"), filled=["Coupon"], passages=[pb.MapPassage()] * 2),
                    pb.MapStateCause(action=pb.MapAction(operation="open_link"), passages=[pb.MapPassage()]),
                ]),
                pb.MapState(id="s2/2", signs=[pb.MapSign(summary="says “Hello”")], hidden=True, causes=[pb.MapStateCause(from_screen_id="s2")]),
            ], unopened=[
                pb.UnopenedControl(control="Pay now", reason=pb.UNOPENED_REASON_HELD, detail="it pays or orders: “pay”"),
                *(pb.UnopenedControl(control=f"Row {row}", reason=pb.UNOPENED_REASON_NOT_REACHED) for row in range(7)),
            ]),
            pb.MapScreen(id="s3", name="Sure?", over_screen_id="s2", small_window=True),
            pb.MapScreen(id="s4", name="Cart help"),
            pb.MapScreen(id="s5", name="Old", hidden=True),
        ],
        arrows=[
            arrow("", "s1", "launch", "com.shop"), OPEN_CART, arrow("s2", "s3", "press_key", "key=ENTER"),
            pb.MapArrow(from_screen_id="s3", to_screen_id="s1", through_package="com.browser"),
        ],
        lanes=[
            pb.MapLane(id="l1", started_at_ms=now - 40 * DAY, app_version={"name": "2.2"}, visits=[{"screen_id": "s1"}, {"screen_id": "s2"}]),
            pb.MapLane(id="l2", started_at_ms=now - 3 * DAY, app_version={"name": "2.3"}, crawled=True,
                       visits=[{"screen_id": "s1"}, {"screen_id": "s2"}, {"screen_id": "s3"}]),
        ],
    )


@pytest.fixture
def maps(fake):
    fake.app_maps.maps["shop"] = shop()
    return fake.app_maps


def test_every_answer_says_how_old_the_map_is(agent, maps):
    then = f"{datetime.date.today() - datetime.timedelta(days=3):%Y-%m-%d} (3 days ago)"
    header = f"Map shop · com.shop 2.3, 2.2 · 4 screens · 2 paths (1 by the crawler), newest {then}\n"
    maps.way = pb.FindWayResponse(found=True, steps=[pb.MapWayStep(arrow=OPEN_CART)])
    for answer in (agent.map("show"), agent.map("show", "home"), agent.map("path", "sure?"), agent.map("blocked")):
        assert answer.startswith(header)
    assert "nothing" not in agent.map().lower() and agent.map().startswith("shop · com.shop · 2 paths, 4 steps")


def test_the_screens_and_one_of_them(agent, maps):
    lines = agent.map("show").splitlines()
    assert "“Home” · seen twice · goes to “Cart”" in lines
    assert "“Cart” · seen twice · goes to “Sure?” · 1 state · 8 not opened" in lines
    assert "“Sure?” (over “Cart”) · seen once · goes to “Home”" in lines
    assert "“Old”" not in "".join(lines) and "1 screen hidden by a person" in lines
    cart = agent.map("show", "Cart")
    assert "  “Home”: Tap “Basket”" in cart and "  Press ENTER → “Sure?”" in cart and " in 2.3" in cart
    assert "  “Pay now”: left alone: it pays or orders: “pay”" in cart
    assert "“Row 4” and 2 more: the crawl ended first" in cart
    assert ("Showed after an action here:\n  Tap “Apply” with a value in “Coupon”: says “No such coupon”, twice\n"
            "  Open a link: says “No such coupon”, once\n") in cart
    assert "Hello" not in cart and "Showed after" not in agent.map("show", "home")
    assert "  com.browser, twice" in agent.map("show", "home")
    assert "  “Sure?”: By itself (through com.browser)" in agent.map("show", "home")


def test_a_screen_is_named_by_the_words_only_it_has(agent, maps):
    assert "“Cart help”" in agent.map("show", "HELP")
    assert "\n“Cart”\n" in agent.map("show", "cart")  # its whole name wins over the longer one
    for wanted, message in {"ca": "several screens: “Cart”, “Cart help”", "basket": "Tap “Basket” leads to “Cart”",
                            "gone": "it has “Home”, “Cart”, “Sure?”, “Cart help”"}.items():
        with pytest.raises(AgentError, match=re.escape(message)):
            agent.map("show", wanted)


def test_the_way_to_a_screen(agent, maps):
    maps.way = pb.FindWayResponse(found=True, steps=[
        pb.MapWayStep(arrow=arrow("", "s1", "cold_launch", "com.shop")),
        pb.MapWayStep(arrow=OPEN_CART, before=[pb.MapAction(operation="set_text", target="Coupon")]),
        pb.MapWayStep(arrow=arrow("s2", "s3", "tap", "Pay", passages=[pb.MapPassage(uncertain=True)])),
    ])
    said = agent.map("path", "Sure?")
    assert ("From the launch to “Sure?”, 3 steps:\n1. Launch → “Home”\n"
            "2. on “Home”: Type in “Coupon”, then Tap “Basket” → “Cart”\n3. on “Cart”: Tap “Pay” → “Sure?” (not certain") in said
    assert "What was typed is not kept" in said and "may have changed" in said
    asked = maps.requests[-1]
    assert (asked.map_name, asked.from_screen_id, asked.to_screen_id) == ("shop", "", "s3")
    agent.map("path", "Sure?", from_screen="Cart")
    assert maps.requests[-1].from_screen_id == "s2"
    maps.way = pb.FindWayResponse()
    assert "No way from “Cart” to “Home” was seen." in agent.map("path", "Home", from_screen="Cart")
    assert "“Home” is where you start." in agent.map("path", "Home", from_screen="Home")


def test_where_the_device_is_and_the_way_from_there(agent, maps):
    with pytest.raises(AgentError, match="no session"):
        agent.map("where")
    agent.attach("emulator-5554")
    maps.located = pb.LocateScreenResponse(screen_id="s2", known=True, look="look/1:a")
    assert agent.map("where").endswith("\nThe device shows “Cart”.")
    asked = maps.requests[-1]
    assert (asked.attached_device_id, asked.map_name) == ("attached-emulator-5554", "shop")
    maps.way = pb.FindWayResponse(found=True, steps=[pb.MapWayStep(arrow=arrow("s2", "s3", "tap", "Pay"))])
    assert "From “Cart” to “Sure?”, 1 step:" in agent.map("path", "Sure?", here=True)
    assert maps.requests[-1].from_screen_id == "s2"
    for located, said in ((pb.LocateScreenResponse(look="look/1:b"), "a screen that is not on the map"),
                          (pb.LocateScreenResponse(other_package="com.browser"), "another app: com.browser")):
        maps.located = located
        assert said in agent.map("where") and said in agent.map("path", "Sure?", here=True)


def test_what_a_crawl_left_out_and_how_to_open_it(agent, maps):
    said = agent.map("blocked")
    assert "“Cart”:\n  “Pay now”: left alone" in said and "“Home”:" not in said
    assert "`map save shop`" in said and "record-screens on --package com.shop" in said and "Ask your user first" in said
    assert "“Row 6”" in agent.map("blocked", "Cart")  # one screen: every name
    assert "Nothing on “Home”" in agent.map("blocked", "Home")


def test_this_session_is_saved_with_the_screen_the_last_input_led_to(fake, agent, maps):
    maps.maps[""] = shop(name="")
    agent.attach("emulator-5554")
    assert agent.map("save") == "saved 2 new steps of this session: shop · com.shop · 2 paths, 6 steps"
    maps.unread_screens = [pb.UnreadScreen(serial="emulator-5554", detail="com.bank was in front")]
    said = agent.map("save", "mine", package="com.shop")
    assert said.splitlines()[1:] == ["The screen emulator-5554 shows now was not saved: com.bank was in front."]
    assert not fake.evidence.policies  # the server reads it: the recording is never switched off
    asked = maps.requests[-1]
    assert asked.read_screens and (asked.map_name, asked.package_name, list(asked.selection.connection_ids)) == ("mine", "com.shop", ["conn-1"])
    assert "Map of this session · com.shop" in (shown := agent.map("show", this_session=True)) and "`map save`" in shown
    agent.map("path", "Cart", this_session=True)
    assert list(maps.requests[-1].selection.connection_ids) == ["conn-1"] and maps.requests[-1].package_name == "com.shop"


def test_which_map_is_asked(agent, maps):
    maps.maps["bank"] = pb.AppMap(name="bank", package_name="com.bank")
    with pytest.raises(AgentError, match=r"name a map with --map: shop \(com.shop\), bank \(com.bank\)"):
        agent.map("show")
    assert agent.map("show", map_name="bank") == "Map bank · com.bank · no screen was kept"
    with pytest.raises(AgentError, match="no map is named 'gone'"):
        agent.map("show", map_name="gone")
    maps.maps.clear()
    assert "no saved map" in agent.map()
    with pytest.raises(AgentError, match="there is no saved map"):
        agent.map("show")


def test_the_paths_that_were_learned_are_told_apart(agent, maps):
    maps.maps["shop"].lanes[0].learned = True
    assert "2 paths (1 by the crawler, 1 learned), newest" in agent.map("show")
    maps.maps["shop"].lanes[1].crawled = False
    assert "2 paths (1 learned), newest" in agent.map("show")


def test_an_attachment_that_may_be_learned_from_later_is_refused_too(agent):
    agent.attach("emulator-5554")  # no app is learned yet
    with pytest.raises(AgentError, match="attached with learning on"):
        agent.attach("emulator-5554", learn=False)


def test_a_session_says_that_it_is_learned_from_or_stays_apart(fake, agent):
    fake.devices.learned = ["com.shop"]
    assert "learning com.shop: " in agent.attach("emulator-5554")
    with pytest.raises(AgentError, match="attached with learning on; detach it first"):
        agent.attach("emulator-5554", learn=False)
    assert "learning" not in agent.attach("other", learn=False)
    assert fake.devices.attach_requests[-1].HasField("learn")


@pytest.mark.parametrize("words", (
    ["path"], ["list", "x"], ["where", "x"], ["show", "--here"], ["path", "a", "--here", "--from", "b"],
    ["show", "--map", "a", "--this-session"], ["save", "a", "--map", "b"], ["show", "--package", "com.shop"],
    ["save", "--this-session"], ["list", "--map", "a"],
))
def test_wrong_options_are_usage_errors(fake, monkeypatch, capsys, words):
    monkeypatch.setenv("TAP_SERVER", fake.address)
    monkeypatch.setenv("TAP_TOKEN", TOKEN)
    assert main(["map", *words]) == 2
    assert "map " in capsys.readouterr().err


@pytest.mark.anyio
async def test_the_mcp_tool(agent, maps):
    async with Client(create_server(lambda _: agent, every_tool=True), mode="legacy") as client:
        shown = await client.call_tool("map", {"action": "show", "value": "Cart"})
        wrong = await client.call_tool("map", {"action": "path"})
    assert not shown.is_error and "Tap “Basket”" in shown.content[0].text
    assert wrong.is_error
