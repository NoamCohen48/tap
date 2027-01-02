"""One conversation: the harness works in a thread, and the phone picks up each step with a request."""

from __future__ import annotations

import itertools
import threading
import time
from collections.abc import Callable

from . import CompanionError
from .harness import Harness, Tool
from .log import log

NOT_DONE = "Not done, because the user said something first. Take it into account: "
MEANWHILE = "Meanwhile the user said: "


class Lost(Exception):
    """The conversation is over, or never was."""


class Talk:
    """The model's side waits in a tool until the phone answers it, and the phone waits in ``next``."""

    def __init__(self, harness: Harness, instructions: str, tools: list[dict]):
        self._harness = harness
        self._changed = threading.Condition()
        self._step: dict | None = None
        """What the phone has to do or say. A call stays here until it is answered."""
        self._reply: str | None = None
        self._calls = threading.Lock()
        self._words: list[str] = []
        self._thinking = self._closed = False
        self._numbers = itertools.count(1)
        self._request = self._heard = 0
        self.seen = time.monotonic()
        harness.open(instructions, [
            Tool(tool["name"], tool["description"], tool["parameters"], self._tool(tool["name"])) for tool in tools
        ])

    def next(self, said: list[str], result: dict | None, patience: float, first: int | None = None) -> dict:
        """The next step: ``{"call": …}``, ``{"text": …}``, ``{"error": …}``, or ``{}`` when there is none yet.

        ``said`` are new words, ``result`` answers the last call. A phone that gives up on a request and asks
        again with new words gets a step that knows them: an action they came before is not done. ``first`` is the
        number of the first of ``said`` in this conversation, so that words sent again are not heard twice."""
        with self._changed:
            self._request += 1
            request = self._request
            new = said if first is None else said[max(0, self._heard - first):]
            self._heard += len(new)
            self._words += new
            if result is not None and self._step is not None and self._step.get("call", {}).get("id") == result["id"]:
                self._answer([result["output"]], MEANWHILE)
            until = time.monotonic() + patience
            while True:
                self.seen = time.monotonic()
                if self._closed:
                    raise Lost()
                if request != self._request:
                    return {}
                if self._words and not self._thinking:
                    self._step = None
                    self._ask()
                elif self._words and self._step is not None:
                    self._answer([], NOT_DONE)
                elif self._step is not None:
                    step = self._step
                    if "call" not in step:
                        self._step = None
                    return step
                elif not self._thinking:
                    raise ValueError("nothing was said")
                left = until - time.monotonic()
                if left <= 0:
                    return {}
                self._changed.wait(left)

    def _answer(self, parts: list[str], why: str) -> None:
        words = [why + "\n".join(self._words)] if self._words else []
        self._reply, self._words, self._step = "\n".join(parts + words), [], None
        self._changed.notify_all()

    def _ask(self) -> None:
        text, self._words, self._thinking = "\n".join(self._words), [], True
        threading.Thread(target=self._work, args=(text,), name="talk", daemon=True).start()

    def _work(self, text: str) -> None:
        began = time.monotonic()
        try:
            step = {"text": self._harness.ask(text)}
        except CompanionError as error:
            step = {"error": str(error)}
        except Exception as error:  # noqa: BLE001 - the phone says it
            step = {"error": f"{type(error).__name__}: {error}"}
        if not self._closed:
            log.info("%s after %.1f s", "failed" if "error" in step else "answered", time.monotonic() - began)
        with self._changed:
            self._step, self._thinking = step, False
            self._changed.notify_all()

    def _tool(self, name: str) -> Callable[[dict], str]:
        def call(arguments: dict) -> str:
            with self._calls, self._changed:  # One at a time, should a model ask for two.
                self._step = {"call": {"id": f"call{next(self._numbers)}", "name": name, "arguments": arguments}}
                self._reply = None
                self._changed.notify_all()
                began = time.monotonic()
                while self._reply is None:
                    if self._closed:
                        raise CompanionError("the conversation ended")
                    self._changed.wait()
                log.info("%s on the phone took %.1f s", name, time.monotonic() - began)
                return self._reply

        return call

    def close(self) -> None:
        with self._changed:
            if self._closed:
                return
            self._closed = True
            self._changed.notify_all()
        self._harness.close()
