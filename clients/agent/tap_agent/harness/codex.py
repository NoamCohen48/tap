"""The installed Codex CLI, as a ``codex app-server`` of the goal's own, with its ChatGPT sign-in."""

from __future__ import annotations

import base64
import json
import os
import re
import shutil
import signal
import subprocess
import tempfile
import threading
from collections.abc import Sequence
from concurrent.futures import ThreadPoolExecutor

from .. import __version__
from ..core import EXIT_USAGE, AgentError
from ..deadline import Deadline, OutOfTime
from . import Conversation, Harness, Reply, Tool

OLDEST = (0, 179)
"""The oldest version known to have ``isolatedDynamicTools``. An older one ignores the field and
would give the model the user's instruction files, MCP servers and Codex's own tools."""


class Codex(Harness):
    def __init__(self, model: str, effort: str, deadline: Deadline):
        super().__init__(model, effort, deadline)
        executable = shutil.which("codex")
        if executable is None:
            raise AgentError("`goal --harness codex` needs the Codex CLI: install it and sign in with `codex login`", EXIT_USAGE)
        self._next = 0
        self._sending = threading.RLock()
        self._results: dict[int, dict] = {}
        self._account: int | None = None
        self._signed_in = False
        self._directory = tempfile.TemporaryDirectory(prefix="tap-goal-")
        self._errors = tempfile.TemporaryFile()
        # An API key in the environment would be billed instead of the subscription.
        environment = {key: value for key, value in os.environ.items() if key not in ("OPENAI_API_KEY", "CODEX_API_KEY")}
        # A group of its own: `codex` may be a script that starts the real program, and killing
        # only the script would leave the pipe open and the read below waiting.
        self._process = subprocess.Popen(
            [executable, "app-server", "--stdio"], cwd=self._directory.name, env=environment, text=True, encoding="utf-8",
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=self._errors, start_new_session=True,
        )
        self._timer = threading.Timer(deadline.left, self._kill)
        self._timer.daemon = True
        self._timer.start()
        # Sends what opens Codex and its conversations while the device is at work. Only `_greet`
        # reads there, and whoever reads next has waited for it (`_Thread.wait`).
        self._opener = ThreadPoolExecutor(1, "codex-opener")
        self._greeted = self._opener.submit(self._greet)

    def _kill(self) -> None:
        if hasattr(os, "killpg"):
            try:
                os.killpg(self._process.pid, signal.SIGKILL)
                return
            except (ProcessLookupError, PermissionError):
                pass
        self._process.kill()

    def _send(self, message: dict) -> None:
        assert self._process.stdin is not None
        try:
            with self._sending:
                self._process.stdin.write(json.dumps(message) + "\n")
                self._process.stdin.flush()
        except (OSError, ValueError) as error:
            raise self._gone() from error

    def _gone(self) -> AgentError:
        if not self.deadline.left:
            return OutOfTime()
        self._errors.seek(0)
        said = self._errors.read().decode(errors="replace").strip().splitlines()[-3:]
        return AgentError("\n".join(["Codex stopped unexpectedly", *said]))

    def _issue(self, method: str, params: dict) -> int:
        with self._sending:
            self._next += 1
            self._send({"id": self._next, "method": method, "params": params})
            return self._next

    def _receive(self) -> dict:
        assert self._process.stdout is not None
        line = self._process.stdout.readline()
        if not line:
            raise self._gone()
        try:
            message = json.loads(line)
        except ValueError:
            raise AgentError(f"Codex sent something unreadable: {line.strip()[:200]}") from None
        if "error" in message and "method" not in message:
            raise AgentError(f"Codex: {message['error'].get('message', 'the request failed')}")
        if "id" in message and "method" not in message:
            self._results[message["id"]] = message["result"]  # perhaps for another conversation
        elif message.get("method") == "thread/tokenUsage/updated":
            last = message["params"]["tokenUsage"]["last"]
            self._count(
                input_tokens=last.get("inputTokens", 0), cached_input_tokens=last.get("cachedInputTokens", 0),
                output_tokens=last.get("outputTokens", 0), replies=1,
            )
        return message

    def _result(self, request: int) -> dict:
        while request not in self._results:
            self._refuse(self._receive())
        return self._results.pop(request)

    def _refuse(self, message: dict) -> None:
        if "method" in message and "id" in message:
            self._send({"id": message["id"], "error": {"code": -32601, "message": "tap-agent serves only its device tools"}})

    def _greet(self) -> None:
        hello = self._result(self._issue("initialize", {
            "clientInfo": {"name": "tap-agent", "version": __version__}, "capabilities": {"experimentalApi": True},
        }))
        self._send({"method": "initialized"})
        version = re.search(r"/(\d+)\.(\d+)", hello.get("userAgent", ""))
        if version is None or (int(version[1]), int(version[2])) < OLDEST:
            raise AgentError(f"`goal` needs Codex {'.'.join(map(str, OLDEST))} or newer: update the Codex CLI", EXIT_USAGE)
        # It takes about a second, in which Codex already opens the conversations.
        self._account = self._issue("account/read", {"refreshToken": False})

    def _check_account(self) -> None:
        if self._signed_in:
            return
        assert self._account is not None
        account = self._result(self._account).get("account") or {}
        if account.get("type") not in ("chatgpt", "chatgptAuthTokens"):
            raise AgentError("`goal --harness codex` uses Codex's ChatGPT sign-in: run `codex login`", EXIT_USAGE)
        self._signed_in = True

    def conversation(self, instructions: str, tools: Sequence[Tool] = (), *, schema: dict | None = None) -> Conversation:
        return _Thread(self, {
            "cwd": self._directory.name, "ephemeral": True, "model": self.model, "serviceTier": "default",
            "approvalPolicy": "never", "sandbox": "read-only", "environments": [],
            # Isolated: without AGENTS.md, the user's MCP servers and every tool of Codex's own.
            "isolatedDynamicTools": True, "baseInstructions": instructions, "developerInstructions": "",
            # Otherwise the middle of a long screen is cut out.
            "config": {"tool_output_token_limit": 100_000},
            "dynamicTools": [{"type": "function", "name": t.name, "description": t.description, "inputSchema": t.schema} for t in tools],
        }, tools, schema)

    def close(self) -> None:
        self._timer.cancel()
        self._kill()
        self._opener.shutdown()
        self._process.wait()
        for stream in (self._process.stdin, self._process.stdout, self._errors):
            if stream is not None:
                try:
                    stream.close()
                except OSError:
                    pass
        self._directory.cleanup()


def _item(part: str | bytes) -> dict:
    if isinstance(part, str):
        return {"type": "inputText", "text": part}
    return {"type": "inputImage", "imageUrl": f"data:image/png;base64,{base64.b64encode(part).decode()}"}


class _Thread(Conversation):
    def __init__(self, codex: Codex, start: dict, tools: Sequence[Tool], schema: dict | None):
        self._codex, self._schema = codex, schema
        self._tools = {tool.name: tool for tool in tools}
        self._id = ""

        def issue() -> int:
            codex._greeted.result()  # it ran before this one, on the same thread
            return codex._issue("thread/start", start)

        self._opening = codex._opener.submit(issue)

    def wait(self) -> None:
        if not self._id:
            request = self._opening.result()
            self._codex._check_account()
            self._id = self._codex._result(request)["thread"]["id"]

    def ask(self, text: str) -> str:
        self.wait()
        codex = self._codex
        codex._issue("turn/start", {
            "threadId": self._id, "effort": codex.effort, "input": [{"type": "text", "text": text}],
            **({"outputSchema": self._schema} if self._schema is not None else {}),
        })
        answer = ""
        while True:
            message = codex._receive()
            method, params = message.get("method"), message.get("params") or {}
            mine = params.get("threadId") == self._id
            if method == "item/tool/call" and "id" in message and mine:
                tool = self._tools.get(params["tool"])
                reply = tool.call(params.get("arguments") or {}) if tool else Reply((f"error: there is no tool {params['tool']!r}",), False)
                codex._send({"id": message["id"], "result": {"contentItems": [_item(part) for part in reply.parts], "success": reply.ok}})
            elif method == "item/completed" and mine and params["item"].get("type") == "agentMessage":
                answer = params["item"]["text"]
            elif method == "turn/completed" and mine:
                turn = params["turn"]
                if turn["status"] != "completed":
                    raise AgentError(f"Codex: {(turn.get('error') or {}).get('message') or turn['status']}")
                return answer
            else:
                codex._refuse(message)
