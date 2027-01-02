"""The programs behind a conversation, scripted: a stand-in for Codex, and the real Claude Code with a stand-in for its API."""
# pyright: reportMissingImports=false

from __future__ import annotations

import http.server
import json
import sys
import threading

import pytest

# Plays PLAN: per turn a list of tool calls, then the final message. What it was sent goes to LOG.
CODEX = '''#!{python}
import json, os, sys
plan = json.load(open(os.environ["PLAN"]))
log = open(os.environ["LOG"], "a")
def send(message):
    print(json.dumps(message), flush=True)
def receive():
    line = sys.stdin.readline()
    if not line:
        sys.exit()
    message = json.loads(line)
    log.write(line); log.flush()
    return message
threads = turns = 0
def play(message):
    global turns
    thread = message["params"]["threadId"]
    send({{"id": message["id"], "result": {{"turn": {{"id": "x"}}}}}})
    turn = plan[turns]; turns += 1; number = 900 + turns
    for name, arguments in turn.get("call", []):
        send({{"id": number, "method": "item/tool/call", "params": {{"threadId": thread, "tool": name, "arguments": arguments}}}})
        while serve(receive()) != number:
            pass
    text = turn["say"]
    send({{"method": "item/completed", "params": {{"threadId": thread, "item": {{"type": "agentMessage", "text": text}}}}}})
    send({{"method": "turn/completed", "params": {{"threadId": thread, "turn": {{"id": "x", "status": "completed"}}}}}})
account = None
def serve(message):
    global threads, account
    method = message.get("method")
    if method == "initialize":
        send({{"id": message["id"], "result": {{"userAgent": "tap-companion/" + os.environ.get("FAKE_CODEX_VERSION", "0.179.0") + " (Linux)"}}}})
    elif method == "account/read":
        account = message["id"]  # answered late, as Codex does: after it was asked for a conversation
        if "ALONE" in os.environ:
            send({{"id": account, "result": {{"account": {{"type": os.environ.get("ACCOUNT", "chatgpt")}}}}}})
    elif method == "thread/start":
        threads += 1
        send({{"id": message["id"], "result": {{"thread": {{"id": f"t{{threads}}"}}}}}})
        if account is not None:
            send({{"id": account, "result": {{"account": {{"type": os.environ.get("ACCOUNT", "chatgpt")}}}}}})
            account = None
    elif method == "model/list":
        if account is not None:
            send({{"id": account, "result": {{"account": {{"type": "chatgpt"}}}}}})
            account = None
        send({{"id": message["id"], "result": {{"nextCursor": None, "data": [
            {{"model": "big", "displayName": "Big", "description": "Thinks long", "hidden": False}},
            {{"model": "secret", "displayName": "Secret", "description": "", "hidden": True}},
        ]}}}})
    elif method == "turn/start":
        play(message)
    else:
        return message.get("id")
while True:
    serve(receive())
'''


@pytest.fixture
def codex(tmp_path, monkeypatch):
    """Puts the scripted ``codex`` on PATH; call it with the plan, get what it received."""
    folder = tmp_path / "bin"
    folder.mkdir()
    program = folder / "codex"
    program.write_text(CODEX.format(python=sys.executable))
    program.chmod(0o755)
    log = tmp_path / "codex.log"
    monkeypatch.setenv("PATH", str(folder))
    monkeypatch.setenv("PLAN", str(tmp_path / "plan.json"))
    monkeypatch.setenv("LOG", str(log))

    def play(*turns):
        (tmp_path / "plan.json").write_text(json.dumps(turns))
        log.write_text("")
        return lambda: [json.loads(line) for line in log.read_text().splitlines()]

    return play


@pytest.fixture
def claude(tmp_path, monkeypatch):
    """Claude Code against an API of the test's own. Call it with what the model does, one list of content blocks per request; get the requests."""
    replies: list[list[dict]] = []
    requests: list[dict] = []

    class Api(http.server.BaseHTTPRequestHandler):
        def log_message(self, format, *args):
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
    pytest.importorskip("claude_agent_sdk")
    setup = tmp_path / "claude"
    setup.mkdir()
    (setup / "CLAUDE.md").write_text("THE USER'S OWN INSTRUCTIONS")
    monkeypatch.setenv("HOME", str(tmp_path))
    monkeypatch.setenv("CLAUDE_CONFIG_DIR", str(setup))
    monkeypatch.setenv("ANTHROPIC_BASE_URL", f"http://127.0.0.1:{server.server_port}")
    monkeypatch.setenv("ANTHROPIC_API_KEY", "not-a-key")
    for name in ("CLAUDE_CODE_OAUTH_TOKEN", "ANTHROPIC_AUTH_TOKEN"):
        monkeypatch.delenv(name, raising=False)

    def play(*turns):
        replies[:] = turns
        requests.clear()
        return requests

    yield play
    server.shutdown()
    server.server_close()
