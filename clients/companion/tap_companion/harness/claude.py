"""Claude through the Claude Agent SDK (the ``claude`` extra), which brings Claude Code unmodified.

Anthropic does not let other products offer the claude.ai sign-in or its limits
(https://code.claude.com/docs/en/agent-sdk/overview), so a claude.ai plan is refused unless the person chose it
for themselves with ``--claude-plan``. Claude Code does the sign-in either way; nothing here reads a credential."""

from __future__ import annotations

import asyncio
import contextlib
import importlib.util
import os
import pathlib
import threading
from collections.abc import Coroutine, Sequence
from concurrent.futures import Future
from typing import Any, TypeVar, cast

from .. import CompanionError
from . import Harness, Tool

T = TypeVar("T")

_ENVIRONMENT = {
    # No request of Claude Code's own beside the conversation's: it would have a model name the session.
    "CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC": "1",
    # The few tools are always sent, not found through a search tool first.
    "ENABLE_TOOL_SEARCH": "false",
    # With _LONGEST_RESULT: a longer result is put in a file, which a model without file tools cannot read.
    "MAX_MCP_OUTPUT_TOKENS": "200000",
}
MODELS = {"sonnet": "Sonnet", "opus": "Opus", "haiku": "Haiku"}
"""Claude Code's own names, which stay right when a newer model comes."""
_LONGEST_RESULT = 500_000
_CLOUDS = ("CLAUDE_CODE_USE_BEDROCK", "CLAUDE_CODE_USE_VERTEX", "CLAUDE_CODE_USE_FOUNDRY")


def installed() -> bool:
    return importlib.util.find_spec("claude_agent_sdk") is not None


def paid() -> bool:
    """Whether an API key or a cloud account is set up, as far as the environment shows."""
    return any(os.environ.get(name) for name in ("ANTHROPIC_API_KEY", *_CLOUDS))


class Claude(Harness):
    """Claude Code on an event loop of its own: a tool must not hold the loop while it waits for the phone."""

    _client: Any = None
    _login = "an API key or cloud account"

    def __init__(self, model: str, effort: str, plans: bool):
        super().__init__(model, effort)
        if not installed():
            raise CompanionError("Claude needs one more package on the computer: pip install 'claude-agent-sdk>=0.2.205,<0.3'")
        self._plans = plans
        # Always the same empty one: Claude Code keeps a folder of its own for every directory it ran in.
        self._directory = pathlib.Path.home() / ".tap" / "companion" / "claude"
        self._directory.mkdir(parents=True, exist_ok=True, mode=0o700)
        self._opening: Future[None] | None = None
        self._loop = asyncio.new_event_loop()
        self._thread = threading.Thread(target=self._loop.run_forever, name="claude", daemon=True)
        self._thread.start()

    def open(self, instructions: str, tools: Sequence[Tool]) -> None:
        self._opening = self._start(self._open(instructions, tools))

    def ask(self, text: str) -> str:
        assert self._opening is not None
        self._result(self._opening)
        return self._result(self._start(self._turn(text)))

    def check(self) -> str:
        self.open("", [])
        assert self._opening is not None
        self._result(self._opening)
        return f"Claude Code, with {self._login}"

    def close(self) -> None:
        if self._loop.is_closed():
            return
        self._start(self._disconnect()).result()
        self._loop.call_soon_threadsafe(self._loop.stop)
        self._thread.join()
        self._loop.close()

    def _start(self, work: Coroutine[Any, Any, T]) -> Future[T]:
        return asyncio.run_coroutine_threadsafe(work, self._loop)

    def _result(self, future: Future[T]) -> T:
        try:
            return future.result()
        except Exception as error:
            if isinstance(error, self._sdk.ClaudeSDKError):
                raise CompanionError(f"Claude: {error}") from error
            raise

    @property
    def _sdk(self) -> Any:
        # Takes most of a second the first time, which `_open` spends in the background.
        import claude_agent_sdk  # pyright: ignore[reportMissingImports]

        return claude_agent_sdk

    async def _open(self, instructions: str, tools: Sequence[Tool]) -> None:
        sdk = self._sdk
        server = sdk.create_sdk_mcp_server("tap", tools=[self._served(tool) for tool in tools])
        self._client = sdk.ClaudeSDKClient(sdk.ClaudeAgentOptions(
            model=self.model, effort=cast(Any, self.effort), system_prompt=instructions, cwd=self._directory,
            # Only the phone's tools, and nothing of the person's: no settings, CLAUDE.md, skills or MCP servers.
            tools=[], mcp_servers={"tap": server}, allowed_tools=["mcp__tap"], permission_mode="dontAsk",
            strict_mcp_config=True, setting_sources=[], skills=[], extra_args={"no-session-persistence": None},
            # A screen may say `@/some/file`: that must stay text and not attach the file.
            verbatim_prompts=True, env=_ENVIRONMENT,
        ))
        await self._client.connect()
        info = await self._client.get_server_info() or {}
        self._check_account(info.get("account") or {})
        self._models = info.get("models") or []

    def catalog(self) -> dict[str, dict[str, str]]:
        """Read Claude Code's model names when the SDK reports them."""
        self.open("", [])
        assert self._opening is not None
        self._opening.result(timeout=60)
        result = {}
        for alias, name in MODELS.items():
            reported = next((item for item in self._models if item.get("value") == alias), {})
            # Such as "Sonnet 5.6 · Most efficient for simpler tasks".
            version, _, about = (reported.get("description") or "").partition(" · ")
            result[f"claude/{alias}"] = {"name": version if about else name, "description": about}
        return result

    def _check_account(self, account: dict) -> None:
        key, token = account.get("apiKeySource"), account.get("tokenSource")
        if key not in (None, "none") or token in ("ANTHROPIC_AUTH_TOKEN", "apiKeyHelper"):
            return
        if account.get("apiProvider") not in (None, "firstParty"):
            return  # Amazon Bedrock, Google Cloud, Microsoft Foundry
        if not self._plans:
            raise CompanionError("Claude needs an API key on the computer, or --claude-plan to use your own plan")
        if not account.get("subscriptionType") and token in (None, "none"):
            raise CompanionError("Claude Code is not signed in on the computer: run claude there and sign in")
        self._login = "your own plan"

    def _served(self, tool: Tool) -> Any:
        one = asyncio.Lock()

        async def call(arguments: dict) -> dict:
            async with one:
                text = await asyncio.get_running_loop().run_in_executor(None, tool.call, arguments)
            return {"content": [{"type": "text", "text": text}]}

        annotations = self._sdk.ToolAnnotations(maxResultSizeChars=_LONGEST_RESULT)
        return self._sdk.tool(tool.name, tool.description, tool.schema, annotations=annotations)(call)

    async def _turn(self, text: str) -> str:
        result = None
        await self._client.query(text)
        async for message in self._client.receive_response():
            if isinstance(message, self._sdk.ResultMessage):
                result = message
        if result is None:
            raise CompanionError("Claude stopped without an answer")
        if result.is_error or result.subtype != "success":
            raise CompanionError(f"Claude: {result.result or '; '.join(result.errors or []) or result.subtype}")
        return result.result or ""

    async def _disconnect(self) -> None:
        if self._opening is not None:
            self._opening.cancel()
        if self._client is not None:
            with contextlib.suppress(Exception):
                await asyncio.wait_for(self._client.disconnect(), 5)
        left = [task for task in asyncio.all_tasks() if task is not asyncio.current_task()]
        for task in left:
            task.cancel()
        await asyncio.gather(*left, return_exceptions=True)
        await self._loop.shutdown_asyncgens()
        await self._loop.shutdown_default_executor()
