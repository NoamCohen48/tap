"""The models a computer offers, including why a program is off."""

from __future__ import annotations

import shutil
import socket
import threading
import time

from .harness import HARNESSES, claude
from .harness.codex import Codex
from .log import log
from .phones import plain

REFRESH, RETRY = 300, 20
"""Seconds until the lists are read again, and after one could not be."""


def unavailable(name: str, plans: bool, managed: bool = False) -> str | None:
    """The setup message shared with doctor. Never includes credential values."""
    if name == "codex":
        return None if shutil.which("codex") else "Codex is not installed. Install the Codex CLI on the computer, then run codex login."
    if not claude.installed():
        return "Claude is not set up. Install tap-companion on the computer with its claude extra."
    if not plans and (managed or not claude.paid()):
        command = "start" if managed else "serve"
        return f"Claude is off. To use your own plan, run tap-companion {command} --claude-plan on the computer."
    return None


class Catalog:
    """Keeps discovery off the server startup path and caches it between requests."""

    def __init__(self, models: list[str], fixed: bool, plans: bool, managed: bool):
        self._fixed, self._plans, self._managed = fixed, plans, managed
        self._defaults: dict[str, dict[str, str] | None] = dict.fromkeys(models)
        if not fixed and any(model.startswith("claude/") for model in models):
            self._defaults.pop(f"claude/{HARNESSES['claude'].model}")
            self._defaults.update({f"claude/{alias}": {"name": name, "description": ""} for alias, name in claude.MODELS.items()})
        self._models: dict[str, dict[str, str] | None] = dict(self._defaults)
        self._next = 0.0
        self._lock = threading.Lock()
        self._refreshing = threading.Event()
        self._refreshing.set()
        self.refresh()

    @property
    def models(self) -> list[str]:
        return list(self._models)

    def offers(self, model: str) -> bool:
        """Also one that was listed before, or under another name: its program then knows best."""
        name = model.partition("/")[0]
        return model in self._models or (not self._fixed and name in HARNESSES and not unavailable(name, self._plans, self._managed))

    def refresh(self) -> None:
        with self._lock:
            if self._fixed or time.monotonic() < self._next or not self._refreshing.is_set():
                return
            self._refreshing.clear()
            threading.Thread(target=self._discover, name="model catalog", daemon=True).start()

    def _discover(self) -> None:
        again = REFRESH
        try:
            found = dict(self._defaults)
            for name in HARNESSES:
                default = HARNESSES[name].model
                if unavailable(name, self._plans, self._managed):
                    continue
                try:
                    program = Codex(default, "low") if name == "codex" else claude.Claude(default, "low", self._plans)
                    try:
                        found.update(program.catalog())
                    finally:
                        program.close()
                except Exception as error:
                    again = RETRY
                    found.update({slug: info for slug, info in self._models.items() if slug.startswith(f"{name}/")})
                    log.info("%s model list unavailable (%s); keeping the last one", name, type(error).__name__)
            self._models = dict(sorted(found.items(), key=lambda entry: entry[0].startswith("claude/")))
        finally:
            with self._lock:
                self._next = time.monotonic() + again
                self._refreshing.set()

    def payload(self) -> dict:
        self.refresh()
        self._refreshing.wait(timeout=2)
        models = self._models
        off = {name.capitalize(): reason for name in HARNESSES
               if (reason := unavailable(name, self._plans, self._managed))}
        return {
            "name": plain(socket.gethostname()), "models": list(models), "details": {slug: info for slug, info in models.items() if info},
            "unavailable": off,
        }
