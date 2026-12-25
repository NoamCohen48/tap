"""``goal --harness claude``: the Claude Code of the Agent SDK against a Claude API of the test's own."""
# pyright: reportMissingImports=false

from __future__ import annotations

import http.server
import json
import threading

import pytest  # type: ignore[import-not-found]

from tap_agent import AgentError, goal
from tap_agent.deadline import Deadline
from tap_agent.harness import Reply, Tool, open_harness

from .test_goal import _taps, pages  # noqa: F401 - a fixture

pytest.importorskip("claude_agent_sdk", reason="needs claude-agent-sdk")


@pytest.fixture
def claude(tmp_path, monkeypatch):
    """Call it with what the model does, one list of content blocks per request; get the requests."""
    replies: list[list[dict]] = []
    requests: list[dict] = []

    class Api(http.server.BaseHTTPRequestHandler):
        def log_message(self, *_):
            pass

        def do_HEAD(self):
            self.send_response(200)
            self.end_headers()

        def do_POST(self):
            requests.append(json.loads(self.rfile.read(int(self.headers["content-length"]))))
            blocks = replies.pop(0) if replies else [{"type": "text", "text": "nothing planned"}]
            number = len(requests)
            self.send_response(200)
            self.send_header("content-type", "text/event-stream")
            self.end_headers()

            def send(kind, **fields):
                self.wfile.write(f"event: {kind}\ndata: {json.dumps({'type': kind, **fields})}\n\n".encode())

            send("message_start", message={
                "id": f"msg_{number}", "type": "message", "role": "assistant", "model": "claude-sonnet-5-5", "content": [],
                "stop_reason": None, "stop_sequence": None,
                "usage": {"input_tokens": 10, "cache_read_input_tokens": 5, "cache_creation_input_tokens": 2, "output_tokens": 1},
            })
            for index, block in enumerate(blocks):
                if block["type"] == "text":
                    send("content_block_start", index=index, content_block={"type": "text", "text": ""})
                    send("content_block_delta", index=index, delta={"type": "text_delta", "text": block["text"]})
                else:
                    send("content_block_start", index=index, content_block={**block, "id": f"toolu_{number}_{index}", "input": {}})
                    send("content_block_delta", index=index, delta={"type": "input_json_delta", "partial_json": json.dumps(block["input"])})
                send("content_block_stop", index=index)
            stop = "tool_use" if blocks[-1]["type"] == "tool_use" else "end_turn"
            send("message_delta", delta={"stop_reason": stop, "stop_sequence": None}, usage={"output_tokens": 7})
            send("message_stop")

    server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Api)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    setup = tmp_path / "claude"
    setup.mkdir()
    (setup / "CLAUDE.md").write_text("THE USER'S OWN INSTRUCTIONS")
    monkeypatch.setenv("HOME", str(tmp_path))
    monkeypatch.setenv("CLAUDE_CONFIG_DIR", str(setup))
    monkeypatch.setenv("ANTHROPIC_BASE_URL", f"http://127.0.0.1:{server.server_port}")
    monkeypatch.setenv("ANTHROPIC_API_KEY", "not-a-key")
    for name in ("TAP_GOAL_CLAUDE_LOGIN", "CLAUDE_CODE_OAUTH_TOKEN", "ANTHROPIC_AUTH_TOKEN"):
        monkeypatch.delenv(name, raising=False)

    def play(*turns):
        replies[:] = turns
        requests.clear()
        return requests

    yield play
    server.shutdown()
    server.server_close()


def _use(name, **arguments):
    return {"type": "tool_use", "name": name, "input": arguments}


def _say(text):
    return [{"type": "text", "text": text}]


def test_a_goal_runs_and_is_checked_with_claude(fake, agent, claude, pages):  # noqa: F811
    requests = claude(
        [_use("mcp__tap__do", steps=["tap text=Apps", "tap text=Default apps"], last=False)], _say("Browser"),
        [_use("StructuredOutput", done=True, answer="Browser is the default.", reason="")],
    )
    outcome = goal.run(agent, "Which browser? @/etc/hostname", harness="claude")
    assert (outcome.done, outcome.answer, outcome.calls, _taps(fake)) == (True, "Browser is the default.", 1, 2)
    assert outcome.usage == {"input_tokens": 51, "cached_input_tokens": 15, "output_tokens": 21, "replies": 3}
    # Three requests and no more: none of Claude Code's own, and nothing of the user's or its tools.
    assert len(requests) == 3 and "THE USER'S OWN INSTRUCTIONS" not in json.dumps(requests)
    assert [tool["name"] for tool in requests[0]["tools"]] == ["mcp__tap__do", "mcp__tap__screen", "mcp__tap__screenshot"]
    assert {tool["name"] for tool in requests[2]["tools"]} == {"mcp__tap__earlier", "mcp__tap__screenshot", "StructuredOutput"}
    first = requests[0]["messages"][0]["content"]
    assert "@/etc/hostname" in (first if isinstance(first, str) else first[0]["text"])
    assert requests[0]["output_config"]["effort"] == "low"


def test_the_last_steps_are_checked_without_another_reply_of_claude(fake, agent, claude, pages):  # noqa: F811
    requests = claude(
        [_use("mcp__tap__do", steps=["tap text=Apps"], last=True)],
        [_use("StructuredOutput", done=False, answer="", reason="not there yet")],
        [_use("mcp__tap__do", steps=["tap text=Default apps"], last=True)],
        [_use("StructuredOutput", done=True, answer="Browser is the default.", reason="")],
    )
    outcome = goal.run(agent, "Which browser?", harness="claude")
    assert (outcome.done, outcome.answer, outcome.calls, _taps(fake)) == (True, "Browser is the default.", 2, 2)
    assert len(requests) == 4 and "not there yet" in json.dumps(requests[2]["messages"])
    assert outcome.usage["replies"] == 4 and outcome.usage["input_tokens"] == 4 * 17


def test_long_results_and_pictures_reach_claude_whole(claude, pages):  # noqa: F811
    png = bytes.fromhex(
        "89504e470d0a1a0a0000000d49484452000000010000000108060000001f15c489"
        "0000000d49444154789c6360606060000000050001a5f645400000000049454e44ae426082"
    )
    text = "\n".join(f"line {number}" for number in range(12_000))
    requests = claude([_use("mcp__tap__look")], _say("seen"))
    harness = open_harness("claude", None, "low", Deadline(60))
    try:
        assert harness.conversation("Look.", [Tool("look", "Look", lambda _: Reply((text, png)))]).ask("go") == "seen"
    finally:
        harness.close()
    sent = json.dumps(requests[1]["messages"])
    assert "line 11999" in sent and '"type": "image"' in sent


def test_what_a_tool_raises_ends_the_conversation(claude):
    def fail(_):
        raise AgentError("the time is over")

    claude([_use("mcp__tap__look"), _use("mcp__tap__look")], _say("never mind"))
    harness = open_harness("claude", None, "low", Deadline(60))
    try:
        with pytest.raises(AgentError, match="the time is over"):
            harness.conversation("Look.", [Tool("look", "Look", fail)]).ask("go")
    finally:
        harness.close()


def test_claude_without_an_api_key_is_refused_before_any_input(fake, agent, claude, pages, monkeypatch):  # noqa: F811
    monkeypatch.delenv("ANTHROPIC_API_KEY")
    requests = claude()
    outcome = goal.run(agent, "Open apps", harness="claude")
    assert "ANTHROPIC_API_KEY" in outcome.reason and outcome.exit_code == 2 and requests == [] and _taps(fake) == 0


@pytest.mark.parametrize(("account", "fits"), [
    ({"apiKeySource": "ANTHROPIC_API_KEY", "tokenSource": "none"}, True),
    ({"apiProvider": "bedrock"}, True),
    ({"subscriptionType": "Claude Pro", "apiProvider": "firstParty"}, False),
    ({"tokenSource": "CLAUDE_CODE_OAUTH_TOKEN", "apiKeySource": "none", "apiProvider": "firstParty"}, False),
])
def test_only_accounts_that_other_programs_may_use(account, fits, monkeypatch):
    monkeypatch.delenv("TAP_GOAL_CLAUDE_LOGIN", raising=False)
    from tap_agent.harness.claude import Claude

    if fits:
        Claude._check_account(account)
    else:
        with pytest.raises(AgentError):
            Claude._check_account(account)


def test_a_claude_ai_sign_in_is_used_by_who_asks_for_it(claude, monkeypatch):
    monkeypatch.delenv("ANTHROPIC_API_KEY")
    monkeypatch.setenv("CLAUDE_CODE_OAUTH_TOKEN", "not-a-token")
    for wanted in ("", "1"):
        monkeypatch.setenv("TAP_GOAL_CLAUDE_LOGIN", wanted)
        requests = claude(_say("hello"))
        harness = open_harness("claude", None, "low", Deadline(60))
        try:
            if wanted:
                assert harness.conversation("Greet.").ask("go") == "hello" and len(requests) == 1
            else:
                with pytest.raises(AgentError, match="TAP_GOAL_CLAUDE_LOGIN=1"):
                    harness.conversation("Greet.").wait()
                assert requests == []
        finally:
            harness.close()


def test_the_choice_without_a_sign_in_says_so(claude, monkeypatch):
    monkeypatch.delenv("ANTHROPIC_API_KEY")
    monkeypatch.setenv("TAP_GOAL_CLAUDE_LOGIN", "1")
    harness = open_harness("claude", None, "low", Deadline(60))
    try:
        with pytest.raises(AgentError, match="not signed in"):
            harness.conversation("Greet.").wait()
    finally:
        harness.close()
