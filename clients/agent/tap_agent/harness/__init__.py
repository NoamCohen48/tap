"""What ``goal`` needs of a model, and the programs that provide it.

A harness runs the model's side of a conversation: it sends the text, runs the tools the model asks
for and returns its final message. ``goal`` knows only this interface. To add one, implement
``Harness`` and ``Conversation`` in a module of its own and name it in ``HARNESSES``."""

from __future__ import annotations

import importlib
from abc import ABC, abstractmethod
from collections.abc import Callable, Sequence
from dataclasses import dataclass, field

from ..deadline import Deadline

EFFORTS = ("low", "medium", "high")
"""The reasoning efforts that every harness takes."""


@dataclass(frozen=True)
class Reply:
    """What a tool answers: texts, and pictures as PNG bytes."""

    parts: tuple[str | bytes, ...]
    ok: bool = True


@dataclass(frozen=True)
class Tool:
    name: str
    description: str
    call: Callable[[dict], Reply]
    """Runs it with the model's arguments. An exception is not for the model: it ends ``ask``."""
    properties: dict = field(default_factory=dict)
    """JSON schemas of the arguments, by name; all are required."""

    @property
    def schema(self) -> dict:
        return {"type": "object", "properties": self.properties, "required": list(self.properties), "additionalProperties": False}


class Conversation(ABC):
    @abstractmethod
    def wait(self) -> None:
        """Returns once the conversation is open. Raises ``AgentError`` when it cannot be, with
        ``EXIT_USAGE`` when the program is too old or its sign-in is missing."""

    @abstractmethod
    def ask(self, text: str) -> str:
        """The model's final message, after running the tools it asked for, one at a time and in
        order. With a schema the message is JSON. A tool may ask another conversation meanwhile. Raises what a tool raised, ``OutOfTime`` at the
        deadline, and ``AgentError`` when the model gave no answer."""


class Harness(ABC):
    """One goal's connection to a model. ``usage`` sums ``input_tokens`` (cached ones included),
    ``cached_input_tokens``, ``output_tokens`` and ``replies``; it is empty until the model is asked."""

    def __init__(self, model: str, effort: str, deadline: Deadline):
        self.model, self.effort, self.deadline = model, effort, deadline
        self.usage: dict[str, int] = {}

    @abstractmethod
    def conversation(self, instructions: str, tools: Sequence[Tool] = (), *, schema: dict | None = None) -> Conversation:
        """A conversation that knows only ``instructions`` and has only ``tools``: nothing of the
        user's own setup (instruction files, MCP servers, skills) and no tool for files or commands.
        It opens in the background, so that the device can work meanwhile: see ``Conversation.wait``."""

    @abstractmethod
    def close(self) -> None: ...

    def _count(self, **counts: int) -> None:
        for name, count in counts.items():
            self.usage[name] = self.usage.get(name, 0) + count


@dataclass(frozen=True)
class _Entry:
    module: str
    cls: str
    model: str


HARNESSES = {
    "codex": _Entry("codex", "Codex", "gpt-6-luna"),
    "claude": _Entry("claude", "Claude", "claude-sonnet-5-5"),
}
DEFAULT = "codex"


def open_harness(name: str, model: str | None, effort: str, deadline: Deadline) -> Harness:
    """Starts the program and does not wait for it. Raises when it is not installed."""
    entry = HARNESSES[name]
    # Imported here: only the harness in use may need a package that is not installed.
    cls = getattr(importlib.import_module(f".{entry.module}", __name__), entry.cls)
    return cls(model or entry.model, effort, deadline)
