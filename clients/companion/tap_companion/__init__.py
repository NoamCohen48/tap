"""The computer's side of the Ask Tap app: it runs Codex or Claude for a phone, whose apps are the tools.

``talk`` is one conversation, ``identity`` who may connect, ``server`` the requests, ``harness`` the models."""

from importlib.metadata import PackageNotFoundError, version

try:
    __version__ = version("tap-companion")
except PackageNotFoundError:
    __version__ = "0"


class CompanionError(Exception):
    """Something the person can act on, in their words."""
