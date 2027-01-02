"""What a conversation needs of a model, and the programs that provide it.

A harness runs the model's side: it sends the text, calls the tools the model asks for and returns its final
message. To add one, implement ``Harness`` in a module of its own and name it in ``HARNESSES``.

``tap-agent goal`` has harnesses for the same programs. They are kept apart on purpose: those end with one goal
and its deadline, these stay open and wait for a person."""

from __future__ import annotations

import importlib
from abc import ABC, abstractmethod
from collections.abc import Callable, Sequence
from dataclasses import dataclass

EFFORTS = ("low", "medium", "high")


@dataclass(frozen=True)
class Tool:
    name: str
    description: str
    schema: dict
    call: Callable[[dict], str]
    """Waits for the phone. What it raises ends ``ask``."""


class Harness(ABC):
    """One started program. It serves one conversation, which ``open`` begins."""

    def __init__(self, model: str, effort: str):
        self.model, self.effort = model, effort

    @abstractmethod
    def open(self, instructions: str, tools: Sequence[Tool]) -> None:
        """Begins a conversation that knows only ``instructions`` and has only ``tools``: nothing of the person's
        own setup (instruction files, MCP servers, skills) and no tool for files or commands. Does not wait."""

    @abstractmethod
    def ask(self, text: str) -> str:
        """The model's final message, after the tools it asked for, one at a time and in order. Raises
        ``CompanionError`` when there is none, such as for a missing sign-in."""

    @abstractmethod
    def check(self) -> str:
        """What is set up, such as the sign-in, for ``doctor``. Raises ``CompanionError`` when a conversation could
        not work. Asks the model nothing. The harness is only closed after it."""

    @abstractmethod
    def close(self) -> None: ...


@dataclass(frozen=True)
class _Entry:
    module: str
    cls: str
    model: str


HARNESSES = {
    "codex": _Entry("codex", "Codex", "gpt-6-luna"),
    "claude": _Entry("claude", "Claude", "sonnet"),
}


def start(name: str, model: str, effort: str, plans: bool) -> Harness:
    """Starts the program and does not wait for it. ``plans``: the person lets Claude use their own plan."""
    entry = HARNESSES[name]
    # Imported here: only the harness in use may need a package that is not installed.
    cls = getattr(importlib.import_module(f".{entry.module}", __name__), entry.cls)
    return cls(model, effort, plans) if name == "claude" else cls(model, effort)
