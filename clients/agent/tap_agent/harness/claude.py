"""Claude through the Claude Agent SDK (the ``claude`` extra), which brings its own Claude Code
program. It is billed to the API key or cloud account that Claude Code finds.

Anthropic does not let other products offer the claude.ai sign-in or its limits
(https://code.claude.com/docs/en/agent-sdk/overview), so a claude.ai
subscription is refused unless its owner chose it for themselves with ``TAP_GOAL_CLAUDE_LOGIN=1``.
Claude Code does the sign-in either way; nothing here reads or keeps a credential."""

from __future__ import annotations

import asyncio
import base64
import contextlib
import importlib.util
import json
import os
import pathlib
import threading
from collections.abc import Callable, Coroutine, Sequence
from concurrent.futures import Future
from typing import Any, TypeVar, cast

from ..core import EXIT_USAGE, AgentError
from ..deadline import Deadline, OutOfTime
from . import Conversation, Harness, Tool

T = TypeVar("T")

_ENVIRONMENT = {
    # No request of Claude Code's own beside the goal's: it would have a model name the session.
    "CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC": "1",
    # The few tools are always sent, not found through a search tool first.
    "ENABLE_TOOL_SEARCH": "false",
    # With _LONGEST_RESULT: a longer result is put in a file, which a model without file tools cannot read.
    "MAX_MCP_OUTPUT_TOKENS": "200000",
}
OWN_LOGIN = "TAP_GOAL_CLAUDE_LOGIN"
"""Set to 1 by somebody who wants goals to run on their own claude.ai plan."""
_LONGEST_RESULT = 500_000
_LONGEST_MESSAGE = 64 << 20
"""Bytes of one message from Claude Code; a tool's screenshot comes back in one."""


class Claude(Harness):
    def __init__(self, model: str, effort: str, deadline: Deadline):
        super().__init__(model, effort, deadline)
        if importlib.util.find_spec("claude_agent_sdk") is None:
            raise AgentError("`goal --harness claude` needs the Claude Agent SDK: pip install 'claude-agent-sdk>=0.2.205,<0.3'", EXIT_USAGE)
        # Always the same empty one: Claude Code keeps a folder of its own for every directory it ran in.
        self.directory = pathlib.Path.home() / ".tap" / "goal"
        self.directory.mkdir(parents=True, exist_ok=True, mode=0o700)
        self._sessions: list[_Session] = []

    def conversation(self, instructions: str, tools: Sequence[Tool] = (), *, schema: dict | None = None) -> Conversation:
        talk = _Session(self, instructions, tools, schema)
        self._sessions.append(talk)
        return talk

    @staticmethod
    def _check_account(account: dict) -> None:
        key, token = account.get("apiKeySource"), account.get("tokenSource")
        if key not in (None, "none") or token in ("ANTHROPIC_AUTH_TOKEN", "apiKeyHelper"):
            return
        if account.get("apiProvider") not in (None, "firstParty"):
            return  # Amazon Bedrock, Google Cloud, Microsoft Foundry
        if os.environ.get(OWN_LOGIN) == "1":
            if account.get("subscriptionType") or token not in (None, "none"):
                return
            raise AgentError(f"{OWN_LOGIN}=1 is set, but Claude Code is not signed in: run `claude` and `/login`", EXIT_USAGE)
        raise AgentError(
            "`goal --harness claude` needs an API key: set ANTHROPIC_API_KEY, or configure Claude Code for a cloud provider. "
            "Anthropic does not let other products offer the claude.ai sign-in; to use your own plan for yourself all the same, "
            f"set {OWN_LOGIN}=1.", EXIT_USAGE,
        )

    def close(self) -> None:
        closing = [session.closing() for session in self._sessions]
        for close in closing:
            close()


def _block(part: str | bytes) -> dict:
    if isinstance(part, str):
        return {"type": "text", "text": part}
    return {"type": "image", "data": base64.b64encode(part).decode(), "mimeType": "image/png"}


class _Session(Conversation):
    """A Claude Code of its own, on an event loop of its own: a tool holds that loop while it runs,
    and may ask another session meanwhile."""

    client: Any = None

    def __init__(self, claude: Claude, instructions: str, tools: Sequence[Tool], schema: dict | None):
        self._claude, self._instructions, self._tools, self._schema = claude, instructions, tools, schema
        self._failed: Exception | None = None
        self._stopped = asyncio.Event()
        self._loop = asyncio.new_event_loop()
        self._thread = threading.Thread(target=self._loop.run_forever, name="claude", daemon=True)
        self._thread.start()
        self._opening = self._start(self._open())

    def _start(self, work: Coroutine[Any, Any, T]) -> Future[T]:
        async def limited() -> T:
            return await asyncio.wait_for(work, self._claude.deadline.left)

        return asyncio.run_coroutine_threadsafe(limited(), self._loop)

    def _result(self, future: Future[T]) -> T:
        try:
            return future.result()
        except (asyncio.TimeoutError, TimeoutError):
            raise OutOfTime() from None
        except Exception as error:
            if isinstance(error, self._sdk.ClaudeSDKError):
                raise AgentError(f"Claude: {error}") from error
            raise

    @property
    def _sdk(self) -> Any:
        # Takes most of a second the first time, which `_open` spends in the background.
        import claude_agent_sdk  # pyright: ignore[reportMissingImports]

        return claude_agent_sdk

    async def _open(self) -> None:
        sdk, claude = self._sdk, self._claude
        server = sdk.create_sdk_mcp_server("tap", tools=[self.served(tool) for tool in self._tools])
        self.client = sdk.ClaudeSDKClient(sdk.ClaudeAgentOptions(
            model=claude.model, effort=cast(Any, claude.effort), system_prompt=self._instructions, cwd=claude.directory,
            # Only the goal's tools, and nothing of the user's: no settings, CLAUDE.md, skills or MCP servers.
            tools=[], mcp_servers={"tap": server}, allowed_tools=["mcp__tap"], permission_mode="dontAsk",
            strict_mcp_config=True, setting_sources=[], skills=[], extra_args={"no-session-persistence": None},
            # A screen may say `@/some/file`: that must stay text and not attach the file.
            verbatim_prompts=True,
            output_format=None if self._schema is None else {"type": "json_schema", "schema": self._schema},
            env=_ENVIRONMENT, max_buffer_size=_LONGEST_MESSAGE,
        ))
        await self.client.connect()
        claude._check_account((await self.client.get_server_info() or {}).get("account") or {})

    def wait(self) -> None:
        self._result(self._opening)

    def closing(self) -> Callable[[], None]:
        """Begins to close, and returns what waits for the end of it."""
        async def disconnect() -> None:
            self._opening.cancel()
            if self._failed is not None:
                # Its tool call was never answered. Without this it would ask the model once more.
                with contextlib.suppress(Exception):
                    await asyncio.wait_for(self.client.interrupt(), 2)
            if self.client is not None:
                await asyncio.gather(self.client.disconnect(), return_exceptions=True)
            left = [task for task in asyncio.all_tasks() if task is not asyncio.current_task()]
            for task in left:
                task.cancel()
            await asyncio.gather(*left, return_exceptions=True)
            await self._loop.shutdown_asyncgens()

        done = asyncio.run_coroutine_threadsafe(disconnect(), self._loop)

        def finish() -> None:
            try:
                done.result()
            finally:
                self._loop.call_soon_threadsafe(self._loop.stop)
                self._thread.join()
                self._loop.close()

        return finish

    def served(self, tool: Tool) -> Any:
        async def call(arguments: dict) -> dict:
            # Runs on the loop's own thread and never waits, so two calls cannot overlap.
            if self._failed is None:
                try:
                    reply = tool.call(arguments)
                    return {"content": [_block(part) for part in reply.parts], "is_error": not reply.ok}
                except Exception as error:  # noqa: BLE001 - raised again by `ask`
                    self._failed = error
                    self._stopped.set()
            # Never answered: the answer would only cost another reply of the model.
            return await asyncio.get_running_loop().create_future()

        annotations = self._sdk.ToolAnnotations(maxResultSizeChars=_LONGEST_RESULT)
        return self._sdk.tool(tool.name, tool.description, tool.schema, annotations=annotations)(call)

    def ask(self, text: str) -> str:
        self.wait()
        return self._result(self._start(self._turn(text)))

    async def _turn(self, text: str) -> str:
        replies: dict[str, dict] = {}
        reading = asyncio.ensure_future(self._read(text, replies))
        stopped = asyncio.ensure_future(self._stopped.wait())
        try:
            await asyncio.wait({reading, stopped}, return_when=asyncio.FIRST_COMPLETED)
            if self._failed is not None:
                for usage in replies.values():  # the turn's own sum never comes
                    self._add(usage, 1)
                raise self._failed
            result = await reading
        finally:
            for task in (reading, stopped):
                task.cancel()
            await asyncio.gather(reading, stopped, return_exceptions=True)
        if result is None:
            raise AgentError("Claude stopped without an answer")
        self._add(result.usage or {}, len(replies))
        if result.is_error or result.subtype != "success":
            raise AgentError(f"Claude: {result.result or '; '.join(result.errors or []) or result.subtype}")
        if result.stop_reason == "refusal":
            raise AgentError(f"Claude declined to go on{': ' + result.result if result.result else ''}")
        if self._schema is not None and result.structured_output is not None:
            return json.dumps(result.structured_output)
        return result.result or ""

    async def _read(self, text: str, replies: dict[str, dict]) -> Any:
        """The turn's result; ``replies`` gets the usage of each of the model's messages."""
        sdk, result = self._sdk, None
        await self.client.query(text)
        async for message in self.client.receive_response():
            if isinstance(message, sdk.AssistantMessage) and message.message_id:
                replies[message.message_id] = message.usage or {}
            elif isinstance(message, sdk.ResultMessage):
                result = message
        return result

    def _add(self, usage: dict, replies: int) -> None:
        cached = usage.get("cache_read_input_tokens") or 0
        self._claude._count(
            input_tokens=(usage.get("input_tokens") or 0) + (usage.get("cache_creation_input_tokens") or 0) + cached,
            cached_input_tokens=cached, output_tokens=usage.get("output_tokens") or 0, replies=replies,
        )
