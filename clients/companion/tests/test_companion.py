"""The computer's side of Ask Tap, over its real connection, with the programs of ``conftest.py``."""

from __future__ import annotations

import hashlib
import http.client
import json
import ssl
import threading
import time

import pytest  # type: ignore[import-not-found]

from tap_companion import CompanionError, cli, harness
from tap_companion import identity as identities
from tap_companion.harness import Harness
from tap_companion.identity import Identity, encoded, proof
from tap_companion.server import Companion, Server, usable
from tap_companion.talk import Lost, Talk

TOOLS = [{"name": "read_screen", "description": "Reads.", "parameters": {"type": "object", "properties": {"app": {"type": "string"}}}}]


class Scripted(Harness):
    """A model that is the test's own function of what it is told and the phone's tool."""

    def __init__(self, work):
        self.work, self.closed = work, False

    def check(self):
        return "scripted"

    def open(self, instructions, tools):
        self.tool = tools[0].call

    def ask(self, text):
        return self.work(text, lambda **arguments: self.tool(arguments))

    def close(self):
        self.closed = True


def talk(work):
    return Talk(Scripted(work), "Be Tap.", TOOLS)


def test_a_call_waits_for_the_phone_and_its_result_reaches_the_model():
    one = talk(lambda text, tool: f"{text}: {tool(app='clock')}")
    step = one.next(["what time"], None, 5)
    assert (step["call"]["name"], step["call"]["arguments"]) == ("read_screen", {"app": "clock"})
    assert one.next([], None, 5) == step  # asked again after a dropped connection
    assert one.next([], {"id": step["call"]["id"], "output": "10:20"}, 5) == {"text": "what time: 10:20"}
    with pytest.raises(ValueError):
        one.next([], None, 5)


def test_an_action_from_before_the_last_words_is_not_done():
    went, go = threading.Event(), threading.Event()

    def work(text, tool):
        went.set()
        go.wait(5)
        return tool(app="dana")

    one = talk(work)
    assert one.next(["write to dana"], None, 0) == {}
    went.wait(5)
    threading.Timer(0.2, go.set).start()
    assert one.next(["no, to noa"], None, 5) == {"text": "Not done, because the user said something first. Take it into account: no, to noa"}


def test_an_answer_from_before_the_last_words_is_not_said():
    go = threading.Event()
    heard = []

    def work(text, tool):
        heard.append(text)
        go.wait(5)
        return f"answer to {text}"

    one = talk(work)
    one.next(["one"], None, 0)
    threading.Timer(0.2, go.set).start()
    assert one.next(["two"], None, 5) == {"text": "answer to two"}
    assert heard == ["one", "two"]


def test_words_said_during_an_action_come_with_its_result():
    one = talk(lambda text, tool: tool())
    step = one.next(["go"], None, 5)
    assert one.next(["faster"], {"id": step["call"]["id"], "output": "ok"}, 5) == {"text": "ok\nMeanwhile the user said: faster"}


def test_the_request_the_phone_gave_up_on_takes_nothing():
    go = threading.Event()
    one = talk(lambda text, tool: go.wait(5) and text)
    got = []
    old = threading.Thread(target=lambda: got.append(one.next(["one"], None, 5)))
    old.start()
    time.sleep(0.1)
    threading.Timer(0.3, go.set).start()
    assert one.next([], None, 5) == {"text": "one"}
    old.join()
    assert got == [{}]


def test_words_that_are_sent_again_are_heard_once():
    go = threading.Event()
    one = talk(lambda text, tool: go.wait(5) and tool())
    one.next(["one"], None, 0, first=0)
    threading.Timer(0.2, go.set).start()
    answer = one.next(["one", "two"], None, 5, first=0)
    assert answer == {"text": "Not done, because the user said something first. Take it into account: two"}


def test_closing_lets_a_waiting_tool_and_the_phone_go():
    one = talk(lambda text, tool: tool())
    one.next(["go"], None, 5)
    one.close()
    with pytest.raises(Lost):
        one.next([], None, 5)


@pytest.fixture
def computer(tmp_path, monkeypatch):
    monkeypatch.setattr(identities, "ROUNDS", 1000)
    monkeypatch.setattr(Companion, "_prepare", lambda *_: None)  # It would start the Codex of this machine.
    said = []
    companion = Companion(Identity(tmp_path / "id"), ["codex/some-model"], "low", False, lambda phone: said.append(phone.name))
    server = Server(companion, "127.0.0.1", 0)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    yield Phone(server.server_address[1], companion, said)
    server.shutdown()
    server.server_close()
    companion.close()


class Phone:
    def __init__(self, port, companion, said):
        self.port, self.companion, self.said, self.key = port, companion, said, ""

    def ask(self, method, path, body=None):
        context = ssl.create_default_context()
        context.check_hostname, context.verify_mode = False, ssl.CERT_NONE
        connection = http.client.HTTPSConnection("127.0.0.1", self.port, context=context, timeout=30)
        connection.connect()
        self.seen = encoded(hashlib.sha256(connection.sock.getpeercert(True) or b"").digest())
        connection.request(method, path, json.dumps(body) if body is not None else None, {"Authorization": f"Bearer {self.key}"})
        reply = connection.getresponse()
        answer = reply.status, json.loads(reply.read())
        connection.close()
        return answer

    def pair(self, code, certificate=None):
        self.ask("GET", "/v1/models")
        return self.ask("POST", "/v1/pair", {"nonce": "n", "proof": proof(code, "phone", certificate or self.seen, "n")})


def test_a_phone_pairs_once_with_the_code_and_then_only_needs_its_key(computer, tmp_path):
    assert computer.ask("GET", "/v1/models")[0] == 401
    code = computer.companion.identity.code
    status, answer = computer.pair(code.lower().replace("-", " "))
    assert status == 200 and answer["proof"] == proof(code, "computer", computer.seen, "n")
    computer.key = answer["key"]
    assert computer.ask("GET", "/v1/models")[1]["models"] == ["codex/some-model"]
    assert computer.pair(code)[0] == 403  # used up
    kept = tmp_path / "id"
    assert computer.key not in (kept / "phones.json").read_text()
    assert all(path.stat().st_mode & 0o077 == 0 for path in kept.iterdir())
    again = Identity(kept)
    phone = again.phones.of(computer.key)
    assert phone and again.fingerprint == computer.seen
    again.phones.remove(phone.id)
    assert Identity(kept).phones.of(computer.key) is None


def test_a_computer_in_between_gets_no_key(computer):
    """It shows the phone a certificate of its own, so the phone's proof is over that one."""
    assert computer.pair(computer.companion.identity.code, certificate="another")[0] == 403


def test_guessing_replaces_the_code(computer):
    code = computer.companion.identity.code
    for _ in range(identities.TRIES):
        assert computer.pair("WRONG")[0] == 403
    assert computer.companion.identity.code != code


def test_a_conversation_with_codex(computer, codex):
    computer.key = computer.pair(computer.companion.identity.code)[1]["key"]
    received = codex({"call": [["read_screen", {"app": "clock"}]], "say": "It is 10:20."}, {"say": "Bye."})
    assert computer.ask("POST", "/v1/conversations", {"model": "claude/x", "instructions": "", "tools": TOOLS})[0] == 400
    status, made = computer.ask("POST", "/v1/conversations", {"model": "codex/some-model", "instructions": "Be Tap.", "tools": TOOLS})
    assert status == 200
    path = f"/v1/conversations/{made['id']}"
    call = computer.ask("POST", f"{path}/next", {"said": ["what time is it"]})
    assert call[0] == 404  # the steps are on the conversation itself
    call = computer.ask("POST", path, {"said": ["what time is it"]})[1]["call"]
    assert computer.ask("POST", path, {"result": {"id": call["id"], "output": "10:20"}}) == (200, {"text": "It is 10:20."})
    assert computer.ask("POST", path, {"said": ["thanks"]}) == (200, {"text": "Bye."})
    start = next(message for message in received() if message.get("method") == "thread/start")["params"]
    assert (start["model"], start["baseInstructions"], start["dynamicTools"][0]["name"]) == ("some-model", "Be Tap.", "read_screen")
    assert computer.ask("DELETE", path)[0] == 200
    assert computer.ask("POST", path, {"said": ["hello"]})[0] == 410


def test_the_next_conversation_finds_a_started_program(tmp_path, monkeypatch):
    opened = []

    def start(name, model, effort, plans):
        opened.append((model, Scripted(lambda text, tool: text)))
        return opened[-1][1]

    monkeypatch.setattr(harness, "start", start)
    companion = Companion(Identity(tmp_path), ["codex/a", "codex/b"], "low", False, print)
    assert [model for model, _ in opened] == ["a"]
    phone, _ = companion.identity.phones.add("Pixel")
    companion.start(phone, "codex/a", "", TOOLS)
    assert [model for model, _ in opened] == ["a", "a"]  # the second waits for the next one
    number = companion.start(phone, "codex/b", "", TOOLS)
    assert [model for model, _ in opened] == ["a", "a", "b", "b"]
    assert [one.closed for _, one in opened] == [True, True, False, False]
    assert companion.talk(number).next(["hi"], None, 5) == {"text": "hi"}
    companion.close()
    assert all(one.closed for _, one in opened)


def test_claude_waits_for_the_phone_too(computer, claude):
    computer.companion.catalog._models["claude/claude-sonnet-5-5"] = None
    computer.key = computer.pair(computer.companion.identity.code)[1]["key"]
    requests = claude([{"type": "tool_use", "name": "mcp__tap__read_screen", "input": {"app": "clock"}}], [{"type": "text", "text": "It is 10:20."}])
    made = computer.ask("POST", "/v1/conversations", {"model": "claude/claude-sonnet-5-5", "instructions": "Be Tap.", "tools": TOOLS})[1]
    path = f"/v1/conversations/{made['id']}"
    call = computer.ask("POST", path, {"said": ["what time is it"]})[1]["call"]
    assert (call["name"], call["arguments"]) == ("read_screen", {"app": "clock"})
    answer = computer.ask("POST", path, {"said": ["quickly"], "result": {"id": call["id"], "output": "10:20"}})
    assert answer == (200, {"text": "It is 10:20."})
    assert "10:20" in json.dumps(requests[-1]["messages"]) and "Meanwhile the user said: quickly" in json.dumps(requests[-1]["messages"])


def test_a_harness_that_cannot_start_says_why(computer, codex, monkeypatch):
    computer.key = computer.pair(computer.companion.identity.code)[1]["key"]
    monkeypatch.setenv("ACCOUNT", "apiKey")
    codex({"say": "never"})
    made = computer.ask("POST", "/v1/conversations", {"model": "codex/some-model", "instructions": "", "tools": TOOLS})[1]
    status, answer = computer.ask("POST", f"/v1/conversations/{made['id']}", {"said": ["hi"]})
    assert status == 200 and "codex login" in answer["error"]


def test_claude_is_offered_only_when_its_owner_set_it_up(monkeypatch):
    pytest.importorskip("claude_agent_sdk")
    for name in ("ANTHROPIC_API_KEY", "CLAUDE_CODE_USE_BEDROCK", "CLAUDE_CODE_USE_VERTEX", "CLAUDE_CODE_USE_FOUNDRY"):
        monkeypatch.delenv(name, raising=False)
    assert not usable("claude", plans=False)
    assert usable("claude", plans=True)
    monkeypatch.setenv("ANTHROPIC_API_KEY", "not-a-key")
    assert usable("claude", plans=False)


def test_a_claude_plan_is_refused_unless_its_owner_chose_it(claude):
    from tap_companion.harness.claude import Claude

    one = Claude("claude-sonnet-5-5", "low", plans=False)
    one._check_account({"apiKeySource": "ANTHROPIC_API_KEY"})
    with pytest.raises(CompanionError, match="--claude-plan"):
        one._check_account({"subscriptionType": "max", "tokenSource": "claude.ai"})
    one._plans = True
    one._check_account({"subscriptionType": "max", "tokenSource": "claude.ai"})
    with pytest.raises(CompanionError, match="not signed in"):
        one._check_account({})
    one.close()


def test_a_model_needs_its_harness(capsys, monkeypatch, tmp_path):
    monkeypatch.setenv("HOME", str(tmp_path))
    monkeypatch.setenv("USERPROFILE", str(tmp_path))
    assert cli.main(["--model", "gpt-6-luna"]) == 2
    assert "codex/NAME" in capsys.readouterr().err


def test_the_proof_is_the_one_the_phone_computes(monkeypatch):
    """Ask Tap's ``ComputerPairingTest`` has the same value."""
    monkeypatch.setattr(identities, "ROUNDS", 1000)
    assert proof("K7QF-9M2X", "phone", "certificate", "nonce") == "NjDMGuRx06-mW7k6b7zi-saJjGjxl3djuMXw7lNKd5Y"


def test_the_codex_models_are_offered_by_name_and_hidden_ones_are_not(codex):
    from tap_companion.catalog import Catalog

    codex()
    catalog = Catalog(["codex/gpt-6-luna"], fixed=False, plans=False, managed=True)
    assert catalog._refreshing.wait(10)
    offer = catalog.payload()
    assert offer["models"] == ["codex/gpt-6-luna", "codex/big"]
    assert offer["details"]["codex/big"] == {"name": "Big", "description": "Thinks long"}
    assert "Claude" in offer["unavailable"] and "Codex" not in offer["unavailable"]
    assert catalog.offers("codex/older") and not catalog.offers("claude/sonnet") and not catalog.offers("other/x")


def test_a_list_that_cannot_be_read_leaves_the_default(codex, monkeypatch):
    from tap_companion.catalog import Catalog

    monkeypatch.setenv("FAKE_CODEX_VERSION", "0.1.0")
    codex()
    catalog = Catalog(["codex/gpt-6-luna"], fixed=False, plans=False, managed=True)
    assert catalog._refreshing.wait(10)
    assert catalog.payload()["models"] == ["codex/gpt-6-luna"]


def test_named_models_are_the_only_ones(codex):
    from tap_companion.catalog import Catalog

    catalog = Catalog(["codex/one"], fixed=True, plans=False, managed=False)
    assert catalog.payload()["models"] == ["codex/one"] and not catalog.offers("codex/two")


def test_claude_lists_its_models_by_version(claude):
    from tap_companion.harness.claude import Claude

    one = Claude("sonnet", "low", plans=False)
    models = one.catalog()
    one.close()
    assert list(models) == ["claude/sonnet", "claude/opus", "claude/haiku"] and all(model["name"] for model in models.values())
