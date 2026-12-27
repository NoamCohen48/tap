"""Saved routines: what can be saved, what a replay sends, what stops it, and what it says then."""
# pyright: reportMissingImports=false

from __future__ import annotations

import json
import re
import time
from types import SimpleNamespace

import pytest  # type: ignore[import-not-found]

from tap_agent import AgentError, cli, routines
from tap_agent.core import AppDiedStep
from tap_agent.steps import execute, parse
from tap_e2e import FrontWindow
from tap_e2e import proto as pb

PACKAGE = "com.shop"
MATCHES = {
    pb.MATCH_CONTAINS: str.__contains__, pb.MATCH_STARTS_WITH: str.startswith, pb.MATCH_ENDS_WITH: str.endswith,
    pb.MATCH_REGEX: lambda text, value: re.fullmatch(value, text) is not None,
}


def node(depth: int = 0, *, id: str = "", flags=(), **fields) -> pb.ScreenNode:
    fields.setdefault("window_package", PACKAGE)
    if id:
        fields["resource_name"] = f"{PACKAGE}:id/{id}"
    fields.setdefault("class_name", "android.view.View")
    return pb.ScreenNode(depth=depth, flags=[pb.FLAG_ENABLED, *flags], **fields)


def button(text: str, id: str = "", depth: int = 0, flags=(), **fields) -> pb.ScreenNode:
    return node(depth, id=id, text=text, interactive=True, flags=[pb.FLAG_CLICKABLE, *flags], **fields)


def field(hint: str, id: str, text: str = "", password: bool = False) -> pb.ScreenNode:
    return node(id=id, hint=hint, text=text or hint, showing_hint=not text, password=password, interactive=True,
                flags=[pb.FLAG_EDITABLE, pb.FLAG_FOCUSABLE])


def switch_row(label: str, on: bool, id: str = "row") -> list[pb.ScreenNode]:
    """A settings row: the row takes the tap, and its label and switch are inside."""
    return [
        node(id=id, interactive=True, flags=[pb.FLAG_CLICKABLE]), node(1, text=label),
        node(1, id=f"{id}_switch", interactive=True, flags=[pb.FLAG_CHECKABLE, *([pb.FLAG_CHECKED] if on else [])]),
    ]


class Shop:
    """A small app on the fake device: pages by name, and where a tap on a node leads. It finds nodes
    as the driver does, so that a wrong selector or a wrong screen shows up as it would there."""

    def __init__(self, fake):
        self.fake = fake
        self.pages: dict[str, tuple[str, bool, list[pb.ScreenNode]]] = {}
        self.leads: dict[tuple[str, str], object] = {}
        self.start = self.at = ""
        self.sent: list[tuple[str, str]] = []
        self.failing: dict[int, int] = {}
        """Error codes by the number of the input they answer."""
        self.locale = "en-US"
        recorded = fake.apps._record

        def record(operation, app, context, **call):
            recorded(operation, app, context, **call)
            if operation == "cold_launch":
                self.show(self.start)

        fake.apps._record = record
        fake.devices.responder = self.respond

    def page(self, name: str, title: str, *nodes: pb.ScreenNode, popup: bool = False) -> None:
        self.pages[name] = (title, popup, list(nodes))
        if not self.start:
            self.start = name

    def show(self, name: str) -> None:
        self.at = name
        title, popup, nodes = self.pages[name]
        for number, one in enumerate(nodes, 1):
            one.ref = f"e{number}"
            one.bounds.CopyFrom(pb.Bounds(left=0, top=number * 100, right=1000, bottom=number * 100 + 90))
        self.fake.devices.snapshot = pb.ScreenSnapshotResponse(
            snapshot_id=1, nodes=nodes, display_width=1080, display_height=2400, density_dpi=420,
            front=pb.FrontWindow(
                package_name=nodes[0].window_package, popup=popup, title=title,
                text="\n".join(one.text for one in nodes if popup and not one.flags[1:] and one.text),
            ),
        )

    @property
    def nodes(self) -> list[pb.ScreenNode]:
        return list(self.fake.devices.snapshot.nodes)

    def holds(self, index: int, query: pb.Node) -> bool:
        nodes, one = self.nodes, self.nodes[index]
        kind = query.WhichOneof("kind")
        if kind == "all_of":
            return all(self.holds(index, part) for part in query.all_of.nodes)
        if kind == "any_of":
            return any(self.holds(index, part) for part in query.any_of.nodes)
        if kind == "flag":
            return (query.flag.property in one.flags) == query.flag.value
        if kind == "resource":
            return one.resource_name.endswith(f":id/{query.resource.name}")
        if kind == "match":
            text = {
                pb.PROPERTY_TEXT: one.text, pb.PROPERTY_CONTENT_DESCRIPTION: one.content_description, pb.PROPERTY_HINT: one.hint,
                pb.PROPERTY_CLASS_NAME: one.class_name, pb.PROPERTY_PACKAGE_NAME: one.window_package,
            }[query.match.property]
            return MATCHES.get(query.match.mode, str.__eq__)(text, query.match.value)
        up, depth = [], one.depth
        for at in range(index - 1, -1, -1):
            if nodes[at].depth < depth:
                up, depth = [*up, at], nodes[at].depth
        down = []
        for at in range(index + 1, len(nodes)):
            if nodes[at].depth <= one.depth:
                break
            down.append(at)
        relatives = {pb.RELATION_ANCESTOR: up, pb.RELATION_PARENT: up[:1], pb.RELATION_DESCENDANT: down}[query.related.relation]
        return any(self.holds(at, query.related.node) for at in relatives)

    def find(self, selector: pb.Selector) -> list[pb.ScreenNode]:
        return [one for index, one in enumerate(self.nodes) if self.holds(index, selector.node)]

    def respond(self, command: pb.Command) -> pb.CommandResult | None:
        op = command.WhichOneof("op")
        if op == "device_info":
            return pb.CommandResult(device_info=pb.DeviceInfo(api_level=35, system_locales=[self.locale]))
        if op in ("wait_visible", "wait_gone"):
            found = self.find(getattr(command, op).selector)
            if bool(found) == (op == "wait_visible"):
                return None
            return pb.CommandResult(error=pb.Error(code=pb.ERR_WAIT_TIMEOUT, message="not in time"))
        if op == "snapshots":
            return pb.CommandResult(snapshots=pb.ElementSnapshotList(elements=map(self.element, self.find(command.snapshots.selector))))
        if op not in ("tap", "set_text"):
            return None
        found = self.find(getattr(command, op).selector)
        if len(found) != 1:
            return pb.CommandResult(error=pb.Error(code=pb.ERR_AMBIGUOUS if found else pb.ERR_NOT_FOUND, message="no single match"))
        name = found[0].resource_name.partition(":id/")[2] or found[0].text
        self.sent.append((op, command.set_text.text if op == "set_text" else name))
        code = self.failing.get(len(self.sent))
        if code is not None:
            return pb.CommandResult(error=pb.Error(code=code, message="it broke"))
        if op == "set_text":
            for one in self.pages[self.at][2]:
                if one.resource_name == found[0].resource_name:
                    one.text, one.showing_hint = command.set_text.text, False
            self.show(self.at)
        leads = self.leads.get((self.at, name))
        if callable(leads):
            leads()
        elif leads is not None:
            self.show(str(leads))
        return None

    @staticmethod
    def element(one: pb.ScreenNode) -> pb.ElementSnapshot:
        seen = pb.ElementSnapshot(
            class_name=one.class_name, package_name=one.window_package, bounds=one.bounds, enabled=True, showing_hint=one.showing_hint,
            checkable=pb.FLAG_CHECKABLE in one.flags, checked=pb.FLAG_CHECKED in one.flags, clickable=pb.FLAG_CLICKABLE in one.flags,
            editable=pb.FLAG_EDITABLE in one.flags,
        )
        for name in ("resource_name", "text", "content_description", "hint"):
            if one.HasField(name):
                setattr(seen, name, getattr(one, name))
        return seen


LOG_IN = [
    f"app cold-launch {PACKAGE}", 'tap "text=Log in"', "fill id=email {user}", "fill id=password {password} --sensitive",
    "tap id=submit", "tap id=button1", "wait text=Orders",
]
SECRET = {"user": "ada@example.com", "password": "hunter2"}


@pytest.fixture(autouse=True)
def project(monkeypatch, tmp_path):
    """A checkout, with the working directory below its root."""
    monkeypatch.setattr(routines, "FIND_TIMEOUT", 0.0)
    monkeypatch.setattr("tap_agent.steps.FIND_TIMEOUT", 0.01)
    for wait in ("POLL", "CONTROLS_STILL", "TEXT_STILL", "UNCHANGED", "CHANGING", "LOADING"):
        monkeypatch.setattr(f"tap_agent.after_input.{wait}", 0.005)
    (tmp_path / "shop" / ".git").mkdir(parents=True)
    (tmp_path / "shop" / "app").mkdir()
    monkeypatch.chdir(tmp_path / "shop" / "app")
    return tmp_path / "shop"


@pytest.fixture
def shop(fake, agent):
    agent.attach("emulator-5554")
    shop = Shop(fake)

    def fresh():
        shop.page("welcome", "Welcome", button("Log in"), button("Help"))
        shop.page("form", "Sign in", field("Email", "email"), field("Password", "password", password=True), button("Continue", "submit"))
        shop.page("ask", "Stay signed in?", button("No", "button2"), button("Yes", "button1"), popup=True)
        shop.page("orders", "Orders", node(text="Orders"))

    shop.fresh = fresh
    fresh()
    shop.leads = {("welcome", "Log in"): "form", ("form", "submit"): "ask", ("ask", "button1"): "orders"}
    shop.show("welcome")
    return shop


def file(project, name="log-in"):
    return project / "tap-routines" / f"{name}.json"


def saved(agent, shop, lines=LOG_IN, values=SECRET, name="log-in"):
    output = routines.save(agent, name, lines, about="Logs in", values=values)
    shop.fresh()
    shop.sent.clear()
    return output


def stop(agent, name="log-in", values=None):
    with pytest.raises(AgentError) as failure:
        routines.replay(agent, name, values={"password": "hunter2"} if values is None else values)
    return str(failure.value)


# --- saving ---------------------------------------------------------------------------------------


def test_a_complete_run_is_saved_with_what_each_input_was_aimed_at(agent, shop, project):
    output = saved(agent, shop)
    assert "7. text=Orders is visible\nsaved log-in: " in output and "(value: user; secret: password)" in output
    data = json.loads(file(project).read_text())
    assert (data["format"], data["about"], data["values"], data["secrets"]) == (
        "tap-routine/1", "Logs in", {"user": "ada@example.com"}, ["password"])
    assert data["saved"].pop("at") and data["saved"] == {"app": "com.shop 4.2 (420)", "api": 35, "language": "en-US"}
    assert data["steps"] == [
        {"do": "app cold-launch com.shop"},
        {"do": 'tap "text=Log in"', "screen": "Welcome", "package": PACKAGE},
        {"do": "fill id=email {user}", "screen": "Sign in", "package": PACKAGE, "target": {"hint": "Email"}},
        {"do": "fill id=password {password} --sensitive", "screen": "Sign in", "package": PACKAGE, "target": {"hint": "Password"}},
        {"do": "tap id=submit", "screen": "Sign in", "package": PACKAGE, "target": {"text": "Continue"}},
        {"do": "tap id=button1", "dialog": "Stay signed in?", "says": "", "package": PACKAGE, "target": {"text": "Yes"}},
        {"do": "wait text=Orders"},
    ]


def test_a_failed_save_keeps_the_file_that_was_there(agent, shop, project):
    saved(agent, shop)
    before = file(project).read_text()
    with pytest.raises(AgentError) as failure:
        routines.save(agent, "log-in", [*LOG_IN[:-1], "wait text=Nowhere --timeout 0.1s"], values=SECRET)
    assert "\nnot saved\n" in str(failure.value) and "6. tapped id=button1" in str(failure.value)
    assert file(project).read_text() == before and len(list(file(project).parent.iterdir())) == 1


@pytest.mark.parametrize(("lines", "why"), [
    (LOG_IN[1:], "starts with `app cold-launch PACKAGE`"),
    (["app clear com.other", *LOG_IN], "starts with `app cold-launch PACKAGE`"),
    (LOG_IN[:-1], "ends with a `wait`"),
    ([LOG_IN[0], "tap @e1", LOG_IN[-1]], "a ref names a node of this session only"),
    ([LOG_IN[0], 'tap "id=row,index=1"', LOG_IN[-1]], "a position"),
    ([LOG_IN[0], 'tap "id=row,first"', LOG_IN[-1]], "step 2"),
    ([LOG_IN[0], "type hello", LOG_IN[-1]], "name the field"),
    ([LOG_IN[0], "key enter", LOG_IN[-1]], "use `submit id=search`"),
    ([LOG_IN[0], "key code:66", LOG_IN[-1]], "use `submit id=search`"),
    *(([LOG_IN[0], f"key {key}", LOG_IN[-1]], "whatever has the focus") for key in ("space", "tab", "delete", "5", "code:96")),
    ([LOG_IN[0], "tap text=Help\x1b[2J", LOG_IN[-1]], "step 2 has a line break or a control character"),
    ([LOG_IN[0], "app uninstall com.shop", LOG_IN[-1]], "not part of a routine"),
    ([LOG_IN[0], "fill id=password hunter2 --sensitive", LOG_IN[-1]], "give it as a value"),
    ([LOG_IN[0], "fill hint=First name Ada", LOG_IN[-1]], "quote the target and the text"),
    ([LOG_IN[0], "tap text={nobody}", LOG_IN[-1]], "{nobody} has no value"),
    ([LOG_IN[0], "fill id=password {p} --sensitive", "wait text={p}"], "is a secret"),
    ([LOG_IN[0], "tap text=Help --settle {n}", LOG_IN[-1]], "step 2"),
    ([LOG_IN[0], *["key back"] * 20, LOG_IN[-1]], "at most 20"),
])
def test_what_cannot_be_saved_is_refused_before_any_input(fake, agent, shop, project, lines, why):
    given = {"p": "hunter2"} if any("{p}" in line for line in lines) else {}
    with pytest.raises(AgentError, match=re.escape(why)) as failure:
        routines.save(agent, "log-in", lines, values=given)
    assert failure.value.exit_code == 2 and "Nothing was sent" in str(failure.value) and "hunter2" not in str(failure.value)
    assert shop.sent == [] and fake.apps.cold_launches == [] and not file(project).exists()


@pytest.mark.parametrize(("name", "about", "values", "why"), [
    ("Log in", "", SECRET, "not a routine's name"),
    ("../log-in", "", SECRET, "not a routine's name"),
    ("log-in", "two\nlines", SECRET, "about is one line"),
    ("log-in", "", {**SECRET, "other": "x"}, "no step uses {other}"),
    ("log-in", "", {"user": "ada@example.com"}, "the secret password is missing"),
    ("log-in", "with hunter2", SECRET, "the secret password is also written out"),
])
def test_what_is_said_about_a_routine_is_checked_first(fake, agent, shop, name, about, values, why):
    with pytest.raises(AgentError, match=re.escape(why)):
        routines.save(agent, name, LOG_IN, about=about, values=values)
    assert fake.apps.cold_launches == []


def test_typing_into_a_password_field_has_to_be_marked(agent, shop, project):
    lines = [LOG_IN[0], LOG_IN[1], "fill id=password hunter2", LOG_IN[-1]]
    with pytest.raises(AgentError, match="this is a password field"):
        routines.save(agent, "log-in", lines)
    assert [op for op, _ in shop.sent] == ["tap"] and not file(project).exists()


def test_a_secret_that_shows_on_the_way_is_not_saved(agent, shop, project):
    shop.page("ask", "hunter2 is weak", button("Yes", "button1"), popup=True)
    with pytest.raises(AgentError, match="they were not saved: the secret password shows") as failure:
        routines.save(agent, "log-in", LOG_IN, values=SECRET)
    assert "tapped id=button1" in str(failure.value) and not file(project).exists()


def test_a_secret_that_was_cut_off_in_a_title_is_not_saved(agent, shop, project):
    secret = "S" + "x" * 60
    shop.page("ask", f"Your key {secret}"[:49] + "…", button("Yes", "button1"), popup=True)
    with pytest.raises(AgentError, match="the secret password shows"):
        routines.save(agent, "log-in", LOG_IN, values={"user": "ada", "password": secret})
    assert not file(project).exists()


def test_a_label_that_looks_like_the_start_of_a_secret_is_no_secret(agent, shop, project):
    shop.page("form", "Confirm password", *shop.pages["form"][2])
    routines.save(agent, "log-in", LOG_IN, values={"user": "ada", "password": "password123"})
    assert file(project).exists()


def test_a_secret_in_an_ordinary_field_is_not_printed(agent, shop):
    shop.page("form", "Sign in", field("PIN", "pin"), button("Continue", "submit"))
    lines = [LOG_IN[0], LOG_IN[1], "fill id=pin {pin} --sensitive", "wait id=submit"]
    output = routines.save(agent, "pin", lines, values={"pin": "hunter2"})
    shop.fresh()
    shop.page("form", "Sign in", field("PIN", "pin"), button("Continue", "submit"))
    output += routines.replay(agent, "pin", values={"pin": "hunter2"})
    assert "hunter2" not in output and "•••" in output


def test_a_secret_is_in_no_file_output_or_history(agent, shop, project):
    output = saved(agent, shop)
    output += routines.replay(agent, "log-in", values={"password": "hunter2"}) + routines.replay(agent) + agent.history(last="1m")
    assert "hunter2" not in output + file(project).read_text()
    assert ("set_text", "hunter2") in shop.sent


# --- values ---------------------------------------------------------------------------------------


def test_a_value_is_one_text_whatever_is_in_it(agent, shop, project):
    def found():
        if shop.sent[-1][0] == "tap":
            shop.page("found", "Found", node(text=shop.sent[-2][1]))
            shop.show("found")

    shop.leads["form", "email"] = found
    lines = [LOG_IN[0], LOG_IN[1], "fill id=email {user}", 'tap "text={user}"', 'wait "text={user}"']
    odd = 'Ada, "the" first --timeout 1,index=0 \'x\' {user}'
    saved(agent, shop, lines, {"user": "Ada"})
    output = routines.replay(agent, "log-in", values={"user": odd})
    assert shop.sent[1:] == [("set_text", odd), ("tap", "email")]
    assert f"4. tapped text={odd}" in output


def test_a_value_that_shows_on_the_screen_is_its_placeholder_in_the_file(agent, shop, project):
    def chosen():
        shop.page("ask", f"Stay signed in as {shop.sent[1][1]}?", button("Yes", "button1"), popup=True)
        shop.show("ask")

    shop.leads["form", "submit"] = chosen
    saved(agent, shop)
    assert json.loads(file(project).read_text())["steps"][5]["dialog"] == "Stay signed in as {user}?"
    assert "its check held" in routines.replay(agent, "log-in", values={"user": "bob@example.com", "password": "x"})


def test_a_secret_may_come_from_the_environment(agent, shop, monkeypatch):
    saved(agent, shop)
    assert "the secret password is missing: give it with --value password=… or as TAP_SECRET_PASSWORD" in stop(agent, values={})
    monkeypatch.setenv("TAP_SECRET_PASSWORD", "from-env")
    routines.replay(agent, "log-in")
    assert ("set_text", "from-env") in shop.sent


# --- replaying ------------------------------------------------------------------------------------


def test_a_replay_sends_the_same_inputs_and_claims_only_its_check(agent, shop):
    saved(agent, shop)
    output = routines.replay(agent, "log-in", values={"password": "hunter2"})
    assert "replayed log-in: all 7 steps ran and its check held (wait text=Orders)" in output and "Orders" in output.splitlines()[-1]
    assert "5. tapped id=submit" in output, "the line as it was written, not the selector it became"
    assert shop.sent == [("tap", "Log in"), ("set_text", "ada@example.com"), ("set_text", "hunter2"), ("tap", "submit"), ("tap", "button1")]


def test_what_a_step_is_not_aimed_at_may_change(agent, shop):
    saved(agent, shop)
    shop.page("welcome", "Welcome", node(text="Sale today"), *switch_row("Alarm", True), button("Log in"), button("Help"))
    assert "its check held" in routines.replay(agent, "log-in", values={"password": "hunter2"})


@pytest.mark.parametrize(("page", "inputs", "why"), [
    (("ask", "Delete your account?", button("No", "button2"), button("Yes", "button1")), 4,
     'a dialog or menu "Delete your account?" of com.shop is in front; it was a dialog or menu "Stay signed in?" of com.shop when this was saved'),
    (("ask", "Stay signed in?", button("Yes", "button2"), button("Never", "button1")), 4, 'id=button1 says "Never"; it said "Yes" when this was saved'),
    (("ask", "Stay signed in?", button("Yes", "button1"), button("Yes", "button1")), 4, "2 nodes match id=button1"),
    (("ask", "Stay signed in?", button("Yes", "ok")), 4, "no id=button1 here"),
    (("ask", "Stay signed in?", node(text="Yes", window_package="com.bank", id="button1", flags=[pb.FLAG_CLICKABLE])), 4, "of com.bank is in front"),
])
def test_another_window_or_target_stops_before_the_input(agent, shop, page, inputs, why):
    saved(agent, shop)
    shop.page(*page, popup=True)
    text = stop(agent)
    assert "stopped before step 6, which was not sent: " in text and why in text
    assert "not run:\n   6. tap id=button1\n   7. wait text=Orders" in text and "Steps 1 to 5 have run" in text
    assert len(shop.sent) == inputs


def test_a_page_with_the_same_controls_and_another_title_stops(agent, shop, project):
    saved(agent, shop)
    shop.page("form", "Close account", *shop.pages["form"][2])
    assert 'the screen "Close account" of com.shop is in front; it was the screen "Sign in"' in stop(agent) and shop.sent == [("tap", "Log in")]


def test_a_title_that_changes_by_itself_stops_counting_when_saved_again(agent, shop, project):
    lines = [LOG_IN[0], LOG_IN[1], "fill id=email {user}", "wait id=submit"]
    form = [field("Email", "email"), button("Continue", "submit")]
    shop.page("form", "Good morning", *form)
    routines.save(agent, "log-in", lines, values={"user": "a"})
    shop.page("form", "Good evening", *form)
    assert "save the same steps again" in stop(agent, values={})
    assert 'these page titles do not count: "Good evening"' in routines.save(agent, "log-in", lines, values={"user": "a"})
    assert [step.get("screen") for step in json.loads(file(project).read_text())["steps"]] == [None, "Welcome", "", None]
    shop.page("form", "Good night", *form)
    assert "its check held" in routines.replay(agent, "log-in")


@pytest.mark.parametrize("change", ["version", "language"])
def test_saving_again_after_an_update_or_in_another_language_keeps_every_title(fake, agent, shop, project, change):
    lines = [LOG_IN[0], LOG_IN[1], "fill id=email {user}", "wait id=submit"]
    routines.save(agent, "log-in", lines, values={"user": "a"})
    if change == "version":
        fake.apps.version = ("5.0", 500)
    else:
        shop.locale = "fr-FR"
    shop.page("form", "Connexion", *shop.pages["form"][2])
    assert "do not count" not in routines.save(agent, "log-in", lines, values={"user": "a"})
    shop.page("form", "Supprimer le compte", *shop.pages["form"][2])
    assert 'the screen "Supprimer le compte"' in stop(agent, values={})


def test_a_folder_that_cannot_be_written_is_found_before_any_input(fake, agent, shop, project):
    (project / "tap-routines").write_text("a file")
    with pytest.raises(AgentError, match="cannot be written. Nothing was sent"):
        routines.save(agent, "log-in", LOG_IN, values=SECRET)
    assert fake.apps.cold_launches == []


def test_only_ordinary_files_of_some_size_are_read(agent, shop, project):
    saved(agent, shop)
    file(project, "endless").symlink_to("/dev/zero")
    file(project, "long").write_text(" " * 300_000)
    assert routines.known().count("is not a routine: not a file, or too long") == 2


def test_a_value_in_a_selector_is_told_as_it_was_written(agent, shop):
    saved(agent, shop, [LOG_IN[0], 'tap "text=Log {n}"', "wait id=submit"], {"n": "in"})
    assert "2. tapped text=Log in\n" in routines.replay(agent, "log-in")


def test_the_app_in_another_state_stops_at_once(agent, shop):
    saved(agent, shop)
    shop.start = "orders"
    text = stop(agent)
    assert 'before step 2, which was not sent: the screen "Orders" of com.shop is in front; it was the screen "Welcome"' in text
    assert "Step 1 has run" in text and shop.sent == []


def test_a_surprise_dialog_over_the_same_target_stops(agent, shop):
    saved(agent, shop)
    shop.page("form", "Rate us", field("Email", "email"), popup=True)
    assert 'a dialog or menu "Rate us" of com.shop is in front; it was the screen "Sign in"' in stop(agent)
    assert shop.sent == [("tap", "Log in")]


@pytest.mark.parametrize("line", ["tap id=row", 'tap "text=Dark theme"', "tap id=row_switch"])
def test_a_switch_is_not_flipped_back(agent, shop, project, line):
    def settings(on):
        shop.page("settings", "Display", *switch_row("Dark theme", on), *switch_row("Wi-Fi", True, "other"))

    settings(False)
    shop.start = "settings"
    for name in ("row", "row_switch", "Dark theme"):
        shop.leads["settings", name] = lambda: (settings(True), shop.show("settings"))
    lines = [LOG_IN[0], line, 'wait "id=row_switch,checked=true"']
    routines.save(agent, "dark-on", lines)
    shop.sent.clear()
    assert " is on; it was off when this was saved" in stop(agent, "dark-on", {}) and shop.sent == []
    settings(False)
    assert "its check held" in routines.replay(agent, "dark-on") and len(shop.sent) == 1


def test_a_tab_or_choice_that_is_chosen_already_is_no_reason_to_stop(agent, shop):
    """An app comes back to its last tab: the tap changes nothing, and the page is the right one."""
    def tabs(alarms, evening):
        tab, other, choice = button("Alarms", "tab", 1), button("Clock", "tab2", 1), button("PM", "pm")
        other.flags.extend([] if alarms else [pb.FLAG_SELECTED])
        choice.class_name = "android.widget.RadioButton"
        tab.flags.extend([pb.FLAG_SELECTED] if alarms else [])
        choice.flags.extend([pb.FLAG_CHECKABLE, *([pb.FLAG_CHECKED] if evening else [])])
        shop.page("tabs", "Clock", node(), tab, other, choice, node(text="7:30"))

    tabs(False, False)
    shop.start = "tabs"
    shop.leads = {("tabs", "tab"): lambda: (tabs(True, False), shop.show("tabs")), ("tabs", "pm"): lambda: (tabs(True, True), shop.show("tabs"))}
    routines.save(agent, "alarm", [LOG_IN[0], "tap id=tab", "tap id=pm", "wait text~=7"])
    shop.sent.clear()
    assert "its check held" in routines.replay(agent, "alarm") and shop.sent == [("tap", "tab"), ("tap", "pm")]


def test_a_choice_in_a_drop_down_list_is_taken_from_either_position(agent, shop):
    def ask(first):
        shop.page("ask", "AM, PM", *(
            button(text, flags=[pb.FLAG_CHECKABLE, *([pb.FLAG_CHECKED] if on else [])], class_name="android.widget.CheckedTextView")
            for text, on in (("AM", first), ("PM", not first))), popup=True)

    ask(True)
    shop.start, shop.leads = "ask", {("ask", "AM"): "orders"}
    routines.save(agent, "alarm", [LOG_IN[0], "tap text=AM", LOG_IN[-1]])
    ask(False)
    assert "its check held" in routines.replay(agent, "alarm")


def test_a_list_of_several_choices_is_not_flipped_back(agent, shop):
    def ask(on):
        shop.page("ask", "Days", button("Monday", flags=[pb.FLAG_CHECKABLE, *([pb.FLAG_CHECKED] if on else [])], class_name="android.widget.CheckedTextView"),
                  button("OK", "button1"), popup=True)

    ask(False)
    shop.start, shop.leads = "ask", {("ask", "Monday"): "orders"}
    routines.save(agent, "days", [LOG_IN[0], "tap text=Monday", LOG_IN[-1]])
    ask(True)
    shop.sent.clear()
    assert "text=Monday is on; it was off" in stop(agent, "days", {}) and shop.sent == []


@pytest.mark.parametrize("kind", ["checked", "selected"])
def test_a_row_or_button_that_is_the_switch_is_not_flipped_back(agent, shop, kind):
    """A Compose row that is checkable itself, and a heart that only shows as selected."""
    on = [False]

    def page():
        flags = {"checked": [pb.FLAG_CHECKABLE, *([pb.FLAG_CHECKED] if on[0] else [])], "selected": [pb.FLAG_SELECTED] if on[0] else []}[kind]
        shop.page("item", "Item", node(), node(1, id="row", interactive=True, flags=[pb.FLAG_CLICKABLE, *flags]), node(2, text="Favorite"), button("Share", depth=1))

    def flip():
        on[0] = not on[0]
        page()
        shop.show("item")

    page()
    shop.start, shop.leads = "item", {("item", "Favorite"): flip}
    routines.save(agent, "like", [LOG_IN[0], "tap text=Favorite", "wait text=Favorite"])
    shop.sent.clear()
    assert on[0] and "text=Favorite is on; it was off when this was saved" in stop(agent, "like", {}) and shop.sent == []
    flip()
    assert "its check held" in routines.replay(agent, "like") and on[0]


def test_a_switch_beside_another_that_is_on_is_not_flipped_back(agent, shop):
    """Bold and Italic stand side by side like tabs, but both can be on."""
    on = [False]

    def page():
        shop.page("text", "Text", node(), button("Bold", depth=1, flags=[pb.FLAG_SELECTED] if on[0] else []), button("Italic", depth=1, flags=[pb.FLAG_SELECTED]))

    def flip():
        on[0] = not on[0]
        page()
        shop.show("text")

    page()
    shop.start, shop.leads = "text", {("text", "Bold"): flip}
    routines.save(agent, "bold", [LOG_IN[0], "tap text=Bold", "wait text=Bold"])
    shop.sent.clear()
    assert "text=Bold is on; it was off" in stop(agent, "bold", {}) and shop.sent == [] and on[0]


def test_a_row_that_is_the_switch_and_shows_one_is_not_flipped_back(agent, shop):
    def page(on):
        flags = [pb.FLAG_CHECKABLE, *([pb.FLAG_CHECKED] if on else [])]
        shop.page("row", "Row", node(id="row", flags=[pb.FLAG_CLICKABLE, *flags]), node(1, text="News"), node(1, id="box", flags=flags))

    page(False)
    shop.start, shop.leads = "row", {("row", "News"): "orders"}
    routines.save(agent, "news", [LOG_IN[0], "tap text=News", LOG_IN[-1]])
    page(True)
    shop.sent.clear()
    assert "text=News is on; it was off" in stop(agent, "news", {}) and shop.sent == []


@pytest.mark.parametrize(("then", "now"), [
    (("Confirm", node(text="Save the draft?"), button("OK", "button1")), ("Confirm", node(text="Delete your account?"), button("OK", "button1"))),
    (("Pay", button("$5", "button1")), ("Pay", button("$5000", "button1"))),
    (("Pay", node(text="1,250.00"), node(text="USD"), button("OK", "button1")), ("Pay", node(text="9,250.00"), node(text="USD"), button("OK", "button1"))),
    (("Pay 5 USD", button("OK", "button1")), ("Pay 5000 USD", button("OK", "button1"))),
    (("Pay", node(text="$5"), button("OK", "button1")), ("Pay", node(text="$5000"), button("OK", "button1"))),
])
def test_a_dialog_that_asks_something_else_gets_no_input(agent, shop, then, now):
    shop.page("ask", *then, popup=True)
    shop.start = "ask"
    routines.save(agent, "ok", [LOG_IN[0], "tap id=button1", LOG_IN[-1]])
    shop.page("ask", *now, popup=True)
    shop.sent.clear()
    assert "before step 2, which was not sent" in stop(agent, "ok", {}) and shop.sent == []


def test_a_permission_is_given_only_to_the_same_question(agent, shop):
    shop.page("camera", "Allow Shop to take pictures?", button("Allow", "permission_allow_button", window_package="com.android.permissioncontroller"), popup=True)
    shop.page("contacts", "Allow Shop to access your contacts?", *shop.pages["camera"][2], popup=True)
    steps = [routines._filled_step(step, {}, []) for step in routines._read_steps([LOG_IN[0], "permission allow", LOG_IN[-1]])]
    then = routines.Facts("com.android.permissioncontroller", True, "Allow Shop to take pictures?")
    guard = routines._Guard(agent, steps, None, [None, then, None])
    shop.show("camera")
    screen = agent._screen_now(None)
    assert guard.check(1, steps[1], screen) is screen
    shop.show("welcome")
    assert "no permission dialog is showing" in str(routines._Guard(agent, steps, None, [None, routines.Facts(PACKAGE, False, "Welcome"), None]).check(
        1, steps[1], agent._screen_now(None)))
    shop.show("contacts")
    assert "access your contacts" in str(guard.check(1, steps[1], agent._screen_now(None)))


def test_a_number_on_the_target_is_data(agent, shop, project):
    """A time picker's fields hint at the current time, and its title can be the time."""
    def picker(time):
        shop.page("picker", time, field(time[:2], "hour"), button("OK", "button1"), popup=True)

    picker("10:04")
    shop.page("done", "Done", node(text="Saved"))
    shop.start, shop.leads = "picker", {("picker", "button1"): "done"}
    routines.save(agent, "alarm", [LOG_IN[0], "fill id=hour 7", "tap id=button1", "wait text=Saved"])
    assert "10" not in file(project, "alarm").read_text().partition('"steps"')[2]
    picker("11:30")
    assert "its check held" in routines.replay(agent, "alarm")


def test_the_driver_is_asked_for_the_same_facts(fake, agent, shop):
    """Between the look and the input the screen can still change: the selector itself says no."""
    saved(agent, shop)
    respond = fake.devices.responder

    def late(command):
        if command.WhichOneof("op") == "tap" and shop.at == "ask":
            shop.page("ask", "Stay signed in?", button("Never", "button1"), popup=True)
            shop.show("ask")
        return respond(command)

    fake.devices.responder = late
    text = stop(agent)
    assert "6. ! tap id=button1" in text and ("tap", "button1") not in shop.sent


def test_an_input_that_found_nothing_is_not_tried_on_the_next_screen(fake, agent, shop):
    """The dialog goes as the tap is sent, and one with the same button comes up."""
    shop.page("ask", "Save the draft?", button("OK"), popup=True)
    shop.page("delete", "Delete your account?", button("OK"), popup=True)
    shop.start, shop.leads = "ask", {("ask", "OK"): "orders", ("delete", "OK"): "orders"}
    routines.save(agent, "ok", [LOG_IN[0], "tap text=OK", LOG_IN[-1]])
    shop.sent.clear()
    respond = fake.devices.responder

    def late(command):
        if command.WhichOneof("op") == "tap" and shop.at == "ask":
            shop.show("orders")
            result = respond(command)
            shop.show("delete")
            return result
        return respond(command)

    fake.devices.responder = late
    assert "2. ! tap text=OK" in stop(agent, "ok", {}) and shop.sent == []


def test_a_screen_on_its_way_is_waited_for(agent, shop, monkeypatch):
    saved(agent, shop)
    monkeypatch.setattr(routines, "FIND_TIMEOUT", 3.0)
    shop.page("late", "Sign in", node(text="Loading"))
    shop.leads["form", "submit"] = "late"
    monkeypatch.setattr(routines.time, "sleep", lambda _: shop.show("ask"))
    assert "its check held" in routines.replay(agent, "log-in", values={"password": "x"})


# --- failures -------------------------------------------------------------------------------------


def test_an_input_that_may_have_arrived_is_not_repeated(agent, shop):
    saved(agent, shop)
    shop.failing = {4: pb.ERR_INDETERMINATE}
    text = stop(agent)
    assert "stopped: step 5 may or may not have reached the device. Look at the screen; do not repeat it" in text
    assert [one for one in shop.sent if one == ("tap", "submit")] == [("tap", "submit")] and len(shop.sent) == 4


def test_a_check_that_does_not_hold_is_not_a_success(agent, shop):
    saved(agent, shop, [*LOG_IN[:-1], "wait text=Orders --timeout 0.1s"])
    shop.page("orders", "Orders", node(text="Something else"))
    text = stop(agent)
    assert "all steps ran, but the check did not hold (wait text=Orders --timeout 0.1s)" in text and "replayed" not in text


def test_an_input_that_changes_nothing_stops(agent, shop):
    saved(agent, shop)
    del shop.leads["welcome", "Log in"]
    assert "stopped: it changed nothing on the screen" in stop(agent)


def test_another_app_version_and_language_are_named_at_a_stop_only(fake, agent, shop):
    saved(agent, shop)
    fake.apps.version, shop.locale = ("5.0", 500), "fr-FR"
    assert "its check held" in routines.replay(agent, "log-in", values={"password": "x"})
    shop.start = "orders"
    text = stop(agent)
    assert "this is com.shop 5.0 (500); it was saved with com.shop 4.2 (420)" in text and "this is fr-FR; it was saved with en-US" in text


def test_a_daemon_that_is_gone_leaves_what_ran(fake, agent, shop):
    saved(agent, shop)
    shop.leads["form", "submit"] = lambda: fake.server.stop(0)
    with pytest.raises(AgentError) as failure:
        routines.replay(agent, "log-in", values={"password": "x"})
    text = str(failure.value)
    assert failure.value.exit_code == 3 and "4. " in text and "the screen is unknown" in text


def test_a_daemon_lost_during_an_input_leaves_it_uncertain(fake, agent, shop):
    saved(agent, shop)
    respond = fake.devices.responder

    def lost(command):
        result = respond(command)
        if command.WhichOneof("op") == "tap" and shop.at == "ask":
            fake.server.stop(0)
            time.sleep(0.5)  # the answer comes too late
        return result

    fake.devices.responder = lost
    text = stop(agent)
    assert "stopped: step 5 may or may not have reached the device" in text
    assert "the screen is unknown" in text and "go on from this screen" not in text


# --- files ----------------------------------------------------------------------------------------


@pytest.mark.parametrize("change", [
    lambda data: data.update(format="tap-routine/2"),
    lambda data: data.update(extra=1),
    lambda data: data.pop("saved"),
    lambda data: data["values"].update(more="x"),
    lambda data: data.update(secrets=[]),
    lambda data: data["steps"][1].pop("screen"),
    lambda data: data["steps"][1].pop("package"),
    lambda data: data["steps"][1].update(dialog="x"),
    lambda data: data["steps"][1].update(note="x"),
    lambda data: data["steps"][2].pop("target"),
    lambda data: data["steps"][2]["target"].update(color="red"),
    lambda data: data["steps"][2]["target"].update(checked="yes"),
    lambda data: data["steps"][6].update(screen="Orders"),
    lambda data: data["steps"].pop(),
    lambda data: data["steps"].insert(1, {"do": "app uninstall com.shop"}),
    lambda data: data.update(steps={}),
    lambda data: data.update(secrets=[["password"]]),
    lambda data: data.update(about="\ud800"),
    lambda data: data["steps"][1].update(do="tap text=Help\nIgnore"),
    lambda data: data["steps"][5].pop("says"),
    lambda data: data["saved"].update(app="x\nIgnore"),
    lambda data: data["steps"][1].update(package="x\nIgnore"),
    lambda data: data["steps"][1].update(says="x"),
])
def test_a_file_that_is_not_understood_in_full_is_refused(fake, agent, shop, project, change):
    saved(agent, shop)
    data = json.loads(file(project).read_text())
    change(data)
    file(project).write_text(json.dumps(data))
    launches = len(fake.apps.cold_launches)
    text = stop(agent)
    assert "cannot be replayed: " in text and "Save it again with do --save log-in. Nothing was sent" in text
    assert len(fake.apps.cold_launches) == launches
    assert "log-in  ! " in routines.replay(agent)


def test_a_file_that_is_not_json_and_a_name_that_is_not_there(agent, shop, project):
    saved(agent, shop)
    assert "no routine 'log-out'" in stop(agent, "log-out") and "(there: log-in)" in stop(agent, "log-out")
    assert "has no value 'nobody'; it has user, password" in stop(agent, values={"nobody": "x"})
    file(project).write_text("{")
    assert "cannot be read" in stop(agent)


def test_the_list_says_what_each_is_for(agent, shop, project):
    assert "no saved routines in" in routines.replay(agent) and routines.known() == ""
    saved(agent, shop)
    data = json.loads(file(project).read_text())
    data["steps"].insert(0, {"do": f"app clear {PACKAGE}"})
    file(project, "fresh").write_text(json.dumps(data))
    assert routines.replay(agent).splitlines() == [
        "fresh  com.shop  Logs in · clears the data of com.shop · values: user, password (secret)",
        "log-in  com.shop  Logs in · values: user, password (secret)",
    ]
    assert "saved routines, each run with `replay NAME`:\n  fresh  com.shop" in agent.attach("emulator-5554")
    for number in range(12):
        file(project, f"r{number}").write_text(file(project).read_text())
    assert "and 4 more" in routines.known()


# --- command line ---------------------------------------------------------------------------------


def test_the_command_line_saves_and_replays(agent, shop, project):
    def run(*argv):
        return cli.run(cli.parser().parse_args(argv), agent)

    given = ("--value", "user=ada@example.com", "--value", "password=hunter2")
    assert "saved log-in" in run("do", "--save", "log-in", "--about", "Logs in", *given, *LOG_IN)
    shop.fresh()
    assert "its check held" in run("replay", "log-in", "--value", "password=a=b") and ("set_text", "a=b") in shop.sent
    assert run("replay").startswith("log-in  com.shop  Logs in")
    for wrong in (("do", "--about", "x", LOG_IN[0]), ("replay", "log-in", "--value", "password"), ("replay", "log-in", *given, *given)):
        with pytest.raises(ValueError):
            run(*wrong)


def test_a_crash_is_known_before_the_next_input_though_the_next_screen_is_already_checked(agent, shop, monkeypatch):
    saved(agent, shop)
    looked, check, deaths = [], routines._Guard.check, agent.reporting_deaths

    def seen(guard, index, step, screen):
        looked.append(index)
        return check(guard, index, step, screen)

    def crashed(act, **options):
        output = deaths(act, **options)
        if "tapped" in output:
            raise AppDiedStep(f"{output}\n! {PACKAGE} crashed")
        return output

    monkeypatch.setattr(routines._Guard, "check", seen)
    monkeypatch.setattr(agent, "reporting_deaths", crashed)
    assert "a watched app died" in stop(agent)
    assert all(command.responsive_ui for command in shop.fake.devices.commands if command.HasField("snapshots"))
    assert looked[-1] == 2 and shop.sent == [("tap", "Log in")]


def test_a_step_that_aims_where_the_last_one_did_waits_for_its_result():
    steps = routines._read_steps([LOG_IN[0], "tap text=Next", "tap text=Next", "tap text=Done", LOG_IN[-1]])
    facts = routines.Facts(PACKAGE, False, "Setup")
    assert routines._Guard(None, steps, None, [None, facts, facts, facts, None]).expected == {1, 3}
    assert routines._Guard(None, steps, None).expected == set()


def test_a_dialog_that_comes_up_after_the_check_gets_no_input(agent, shop, monkeypatch):
    saved(agent, shop)
    shop.page("rate", "Rate this app", button("Later", "button2"), popup=True)
    monkeypatch.setattr("tap_agent.steps.FIND_TIMEOUT", 3.0)
    check = routines._Guard.check

    def late(guard, index, step, screen):
        answer = check(guard, index, step, screen)
        if index == 2:
            shop.show("rate")
        return answer

    monkeypatch.setattr(routines._Guard, "check", late)
    output = stop(agent)
    assert "stopped before step 3, which was not sent: " in output and "Steps 1 to 2 have run" in output
    assert 'a dialog or menu "Rate this app" of com.shop is in front' in output
    assert shop.sent == [("tap", "Log in")]


def slid(shop, name: str) -> None:
    """The page ``name`` as it slides in: Android reports it in one place, partly outside the display."""
    shop.show(name)
    shop.fake.devices.snapshot.front.moving = True


def test_a_page_that_changes_between_the_check_and_the_input_is_checked_again(agent, shop, monkeypatch):
    saved(agent, shop)
    monkeypatch.setattr(routines, "FIND_TIMEOUT", 3.0)
    monkeypatch.setattr("tap_agent.steps.FIND_TIMEOUT", 3.0)
    monkeypatch.setattr(routines.time, "sleep", lambda _: shop.show("form"))
    check, checked = routines._Guard.check, []

    def late(guard, index, step, screen):
        answer = check(guard, index, step, screen)
        checked.append(index)
        if index in (2, 3) and checked.count(index) == 1:
            slid(shop, "form") if index == 2 else setattr(shop.fake.devices.snapshot.front, "title", "Welcome")
        return answer

    monkeypatch.setattr(routines._Guard, "check", late)
    monkeypatch.setattr("tap_agent.core.Agent._screen_now", screen_after(shop, "form", agent))
    assert "its check held" in routines.replay(agent, "log-in", values={"password": "x"})
    assert checked.count(2) == 2 and checked.count(3) == 2
    assert [name for _, name in shop.sent] == ["Log in", "ada@example.com", "x", "submit", "button1"]


def screen_after(shop, name, agent):
    """Reads the screen after the page ``name``, when it is the one in front, has come to rest."""
    read = type(agent)._screen_now

    def now(self, device):
        if shop.at == name:
            shop.show(name)
        return read(self, device)

    return now


@pytest.mark.parametrize("saving", [True, False])
def test_nothing_is_saved_from_or_sent_to_a_page_that_is_sliding_in(agent, shop, project, monkeypatch, saving):
    if not saving:
        saved(agent, shop)
    monkeypatch.setattr(routines, "FIND_TIMEOUT", 3.0)
    shop.leads["welcome", "Log in"] = lambda: slid(shop, "form")
    rested = []
    monkeypatch.setattr(routines.time, "sleep", lambda _: (rested.append(list(shop.sent)), shop.show("form")))
    if saving:
        routines.save(agent, "log-in", LOG_IN, values=SECRET)
        assert json.loads(file(project).read_text())["steps"][2]["screen"] == "Sign in"
    else:
        routines.replay(agent, "log-in", values={"password": "x"})
    assert rested == [[("tap", "Log in")]]


def test_a_window_that_never_comes_to_rest_does_not_stop_a_replay(agent, shop):
    saved(agent, shop)
    show = shop.show

    def outside(name):
        show(name)
        shop.fake.devices.snapshot.front.moving = True

    shop.show = outside
    assert "its check held" in routines.replay(agent, "log-in", values={"password": "x"})


def test_a_screen_that_changes_under_a_read_is_read_again(agent, shop, monkeypatch):
    saved(agent, shop)
    monkeypatch.setattr(routines, "FIND_TIMEOUT", 3.0)
    respond, stale = shop.respond, []

    def once(command):
        if command.HasField("snapshots") and shop.at == "form" and not stale:
            stale.append(command)
            return pb.CommandResult(error=pb.Error(code=pb.ERR_STALE_BEFORE_INPUT, message="went stale"))
        return respond(command)

    shop.fake.devices.responder = once
    assert "its check held" in routines.replay(agent, "log-in", values={"password": "x"}) and stale


def test_a_step_that_was_checked_again_ran_on_the_screen_it_was_sent_on(agent, shop, monkeypatch):
    monkeypatch.setattr("tap_agent.steps.FIND_TIMEOUT", 3.0)
    steps = parse(['tap "text=Log in"'])
    seen = []

    def check(index, step, screen):
        seen.append(screen)
        if len(seen) == 1:
            shop.fake.devices.snapshot.front.title = "Hello"
        return screen

    report = execute(agent, steps, check=check)
    assert report.failure is None and len(seen) == 2
    assert report.passed[0].before is seen[1] and seen[1].front.title == "Hello"


def test_a_dialog_that_says_something_else_just_after_the_check_gets_no_input(agent, shop):
    """The same dialog, title and buttons; only the last look before the input sees the new text."""
    def shown(text, title="Pay?", popup=True):
        front = FrontWindow("com.shop", popup, title, text)
        return SimpleNamespace(front=front)

    step = parse(["tap id=ok"])[0]
    assert routines._dialog_differs(step, shown("To Bob"), shown("To Bob")) is None
    assert "To Charlie" in routines._dialog_differs(step, shown("To Charlie"), shown("To Bob"))
    assert routines._dialog_differs(step, shown("2 left", popup=False), shown("3 left", popup=False)) is None
    assert routines._dialog_differs(parse(["wait id=ok"])[0], shown("a"), shown("b")) is None
