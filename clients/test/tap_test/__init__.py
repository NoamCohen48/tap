"""tap-test: a browser app that lists, runs and shows a project's tests (``tap-test ui``)."""

from importlib.metadata import PackageNotFoundError
from importlib.metadata import version as _dist_version

try:
    __version__ = _dist_version("tap-test")
except PackageNotFoundError:  # running from a checkout without an install
    __version__ = "0.0.0+unknown"
