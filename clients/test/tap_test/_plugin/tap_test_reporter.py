"""Loaded into the project's own pytest by ``tap-test``: writes what pytest does, a JSON object per
line, to the file ``TAP_TEST_EVENTS`` names. ``tap_test.events`` describes them.

It runs in the project's environment, which need not have ``tap-test`` in it: only pytest and the
standard library here, no import from this package."""

from __future__ import annotations

import json
import os

_FILE = "TAP_TEST_EVENTS"
_MAX_TEXT = 200_000


def pytest_configure(config):
    path = os.environ.get(_FILE)
    # Workers of pytest-xdist pass their reports to the controller, which writes for all.
    if path and not hasattr(config, "workerinput"):
        config.pluginmanager.register(_Reporter(config, path), "tap-test-reporter-file")


class _Reporter:
    def __init__(self, config, path):
        self._file = open(path, "a", encoding="utf-8")
        self._outcomes = {}
        self._reasons = {}
        self._write("session", root=str(config.rootpath), apps=_apps(config))

    def _write(self, kind, **fields):
        # ASCII, so that a lone surrogate in a test's name or text cannot fail the write.
        self._file.write(json.dumps({"type": kind, **fields}) + "\n")
        self._file.flush()

    def pytest_collectreport(self, report):
        if report.failed:
            self._write("collect_error", file=report.nodeid.split("::")[0], text=_text(report))

    def pytest_collection_finish(self, session):
        for item in session.items:
            path, line, _ = item.location
            names = item.nodeid.split("::")
            self._write(
                "test", id=item.nodeid, name=item.name, file=names[0] or path, line=(line or 0) + 1,
                group=" › ".join(names[1:-1]) if "[" not in "".join(names[1:-1]) else "",
                uses_device="tap_devices" in getattr(item, "fixturenames", ()),
            )
        self._write("listed")

    def pytest_runtest_logstart(self, nodeid):
        self._outcomes[nodeid] = "passed"
        self._write("start", id=nodeid)

    def pytest_runtest_logreport(self, report):
        outcome = report.outcome
        if outcome == "rerun":  # pytest-rerunfailures: another attempt follows under the same id
            self._outcomes[report.nodeid] = "passed"
        elif outcome == "failed" or (outcome == "skipped" and self._outcomes.get(report.nodeid) == "passed"):
            self._outcomes[report.nodeid] = outcome
        if outcome in ("failed", "rerun"):
            crash = getattr(report.longrepr, "reprcrash", None)
            self._write(
                "failure", id=report.nodeid, text=_text(report), message=getattr(crash, "message", "") or "",
                file=str(getattr(crash, "path", "") or ""), line=getattr(crash, "lineno", 0) or 0,
            )
        elif outcome == "skipped":
            reason = report.longrepr[2] if isinstance(report.longrepr, tuple) else getattr(report, "wasxfail", "")
            self._reasons[report.nodeid] = str(reason)

    def pytest_runtest_logfinish(self, nodeid):
        outcome, reason = self._outcomes.pop(nodeid, "passed"), self._reasons.pop(nodeid, "")
        self._write("finish", id=nodeid, outcome=outcome, message=reason if outcome == "skipped" else "")


def _text(report):
    try:
        text = report.longreprtext
    except Exception:
        text = str(report.longrepr)
    return text if len(text) <= _MAX_TEXT else text[:_MAX_TEXT] + "\n… cut"


def _apps(config):
    """The apps whose screens the Tap plugin keeps, by its own settings."""
    named = os.environ.get("TAP_SCREENS")
    if not named:
        try:
            named = config.getini("tap_screens")
        except (KeyError, ValueError):  # the Tap plugin is not installed or not loaded
            named = ""
    return [app.strip() for app in (named or "").split(",") if app.strip()]
