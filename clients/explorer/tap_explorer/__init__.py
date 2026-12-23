"""Tap Explorer: a map of an app's screens, drawn from Tap sessions (``tap-explorer``)."""

from importlib.metadata import PackageNotFoundError
from importlib.metadata import version as _dist_version

try:
    __version__ = _dist_version("tap-explorer")
except PackageNotFoundError:  # running from a checkout without an install
    __version__ = "0.0.0+unknown"
