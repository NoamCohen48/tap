"""The installed Codex CLI, as a ``codex app-server`` of this conversation's own, with its ChatGPT sign-in."""

from __future__ import annotations

import json
import os
import re
import shutil
import signal
import subprocess
import tempfile
import threading
from collections.abc import Sequence
from concurrent.futures import Future, ThreadPoolExecutor

from .. import CompanionError, __version__
from . import Harness, Tool

OLDEST = (0, 179)
"""The oldest version known to have ``isolatedDynamicTools``. An older one ignores the field and
would give the model the person's instruction files, MCP servers and Codex's own tools."""


class Codex(Harness):
    def __init__(self, model: str, effort: str):
        super().__init__(model, effort)
        executable = shutil.which("codex")
        if executable is None:
            raise CompanionError("Codex is not installed on the computer")
        self._next = 0
        self._results: dict[int, dict] = {}
        self._tools: dict[str, Tool] = {}
        self._opening: Future[str] | None = None
        self._directory = tempfile.TemporaryDirectory(prefix="tap-companion-")
        self._errors = tempfile.TemporaryFile()
        # An API key in the environment would be billed instead of the subscription.
        environment = {key: value for key, value in os.environ.items() if key not in ("OPENAI_API_KEY", "CODEX_API_KEY")}
        # A group of its own: `codex` may be a script that starts the real program, and killing
        # only the script would leave the pipe open and the read below waiting.
        self._process = subprocess.Popen(
            [executable, "app-server", "--stdio"], cwd=self._directory.name, env=environment, text=True, encoding="utf-8",
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=self._errors, start_new_session=True,
        )
        # One thread talks to Codex, so that it can start while nobody has asked for anything yet.
        self._worker = ThreadPoolExecutor(1, "codex")
        self._greeting = self._worker.submit(self._greet)
        self._closing = threading.Lock()

    def open(self, instructions: str, tools: Sequence[Tool]) -> None:
        self._tools = {tool.name: tool for tool in tools}
        self._opening = self._worker.submit(self._begin, instructions)

    def ask(self, text: str) -> str:
        assert self._opening is not None
        self._greeting.result()
        return self._worker.submit(self._turn, self._opening.result(), text).result()

    def check(self) -> str:
        self._greeting.result()
        self._worker.submit(lambda: self._signed_in(self._issue("account/read", {"refreshToken": False}))).result()
        return f"Codex {self._version}, signed in with ChatGPT"

    def catalog(self) -> dict[str, dict[str, str]]:
        """Read the signed-in account's visible models without starting a conversation."""
        return self._worker.submit(self._catalog).result(timeout=60)  # It starts slowly on a busy computer.

    def _catalog(self) -> dict[str, dict[str, str]]:
        self._greeting.result()
        account = self._issue("account/read", {"refreshToken": False})
        cursor = None
        seen = set()
        models = {}
        while True:
            page = self._result(self._issue("model/list", {"includeHidden": False, "cursor": cursor}))
            for model in page["data"]:
                if not model["hidden"]:
                    models[f"codex/{model['model']}"] = {
                        "name": model["displayName"], "description": model["description"],
                    }
            cursor = page.get("nextCursor")
            if not cursor or cursor in seen:
                self._signed_in(account)
                return models
            seen.add(cursor)

    def close(self) -> None:
        with self._closing:
            if self._process.returncode is not None:
                return
            self._kill()
            self._process.wait()
        self._worker.shutdown()
        for stream in (self._process.stdin, self._process.stdout, self._errors):
            if stream is not None:
                try:
                    stream.close()
                except OSError:
                    pass
        self._directory.cleanup()

    def _kill(self) -> None:
        if hasattr(os, "killpg"):
            try:
                os.killpg(self._process.pid, signal.SIGKILL)
                return
            except (ProcessLookupError, PermissionError):
                pass
        self._process.kill()

    def _greet(self) -> None:
        hello = self._result(self._issue("initialize", {
            "clientInfo": {"name": "tap-companion", "version": __version__}, "capabilities": {"experimentalApi": True},
        }))
        self._send({"method": "initialized"})
        version = re.search(r"/(\d+)\.(\d+)", hello.get("userAgent", ""))
        self._version = f"{version[1]}.{version[2]}" if version else ""
        if version is None or (int(version[1]), int(version[2])) < OLDEST:
            raise CompanionError(f"Codex on the computer is too old: update it to {'.'.join(map(str, OLDEST))} or newer")

    def _begin(self, instructions: str) -> str:
        self._greeting.result()  # It ran before this, on the same thread.
        account = self._issue("account/read", {"refreshToken": False})
        thread = self._issue("thread/start", {
            "cwd": self._directory.name, "ephemeral": True, "model": self.model, "serviceTier": "default",
            "approvalPolicy": "never", "sandbox": "read-only", "environments": [],
            # Isolated: without AGENTS.md, the person's MCP servers and every tool of Codex's own.
            "isolatedDynamicTools": True, "baseInstructions": instructions, "developerInstructions": "",
            # Otherwise the middle of a long screen is cut out.
            "config": {"tool_output_token_limit": 100_000},
            "dynamicTools": [
                {"type": "function", "name": t.name, "description": t.description, "inputSchema": t.schema} for t in self._tools.values()
            ],
        })
        self._signed_in(account)
        return self._result(thread)["thread"]["id"]

    def _signed_in(self, account: int) -> None:
        if (self._result(account).get("account") or {}).get("type") not in ("chatgpt", "chatgptAuthTokens"):
            raise CompanionError("Codex is not signed in with ChatGPT: run codex login on the computer")

    def _turn(self, thread: str, text: str) -> str:
        self._issue("turn/start", {"threadId": thread, "effort": self.effort, "input": [{"type": "text", "text": text}]})
        answer = ""
        while True:
            message = self._receive()
            method, params = message.get("method"), message.get("params") or {}
            if method == "item/tool/call" and "id" in message:
                tool = self._tools.get(params["tool"])
                output = tool.call(params.get("arguments") or {}) if tool else f"error: there is no tool {params['tool']!r}"
                self._send({"id": message["id"], "result": {"contentItems": [{"type": "inputText", "text": output}], "success": tool is not None}})
            elif method == "item/completed" and params["item"].get("type") == "agentMessage":
                answer = params["item"]["text"]
            elif method == "turn/completed":
                turn = params["turn"]
                if turn["status"] != "completed":
                    raise CompanionError(f"Codex: {(turn.get('error') or {}).get('message') or turn['status']}")
                return answer
            else:
                self._refuse(message)

    def _issue(self, method: str, params: dict) -> int:
        self._next += 1
        self._send({"id": self._next, "method": method, "params": params})
        return self._next

    def _send(self, message: dict) -> None:
        assert self._process.stdin is not None
        try:
            self._process.stdin.write(json.dumps(message) + "\n")
            self._process.stdin.flush()
        except (OSError, ValueError) as error:
            raise self._gone() from error

    def _receive(self) -> dict:
        assert self._process.stdout is not None
        line = self._process.stdout.readline()
        if not line:
            raise self._gone()
        try:
            message = json.loads(line)
        except ValueError:
            raise CompanionError("Codex sent something unreadable") from None
        if "error" in message and "method" not in message:
            raise CompanionError(f"Codex: {message['error'].get('message', 'the request failed')}")
        if "id" in message and "method" not in message:
            self._results[message["id"]] = message["result"]
        return message

    def _result(self, request: int) -> dict:
        while request not in self._results:
            self._refuse(self._receive())
        return self._results.pop(request)

    def _refuse(self, message: dict) -> None:
        if "method" in message and "id" in message:
            self._send({"id": message["id"], "error": {"code": -32601, "message": "only the phone's tools are served"}})

    def _gone(self) -> CompanionError:
        self._errors.seek(0)
        said = self._errors.read().decode(errors="replace").strip().splitlines()[-1:]
        return CompanionError(": ".join(["Codex stopped unexpectedly", *said]))
