"""What happened: the session's history, evidence bundles and app maps."""

from __future__ import annotations

import contextlib
import os
from collections.abc import Sequence

from tap_e2e import TapError  # pyright: ignore[reportMissingImports]

from ..records import RecordError
from .base import AgentBase
from .common import AgentError


class Histories(AgentBase):
    def capture(self, action: str | None = None, name: str | None = None, device: str | None = None,
                out: str | os.PathLike[str] | None = None, *, last: str | None = None, start: str | None = None,
                long: bool = False, older_than: str | None = None, all_captures: bool = False, as_json: bool = False,
                newer_than: str | None = None, since: str | None = None) -> str:
        """Without ``action``: one evidence bundle in a new private directory, labelled ``name``
        when given: the device's state now (screenshot, hierarchy, device info, driver log,
        logcat, crashes, activities, windows) and what happened on it, as ``history.txt``
        (``history --logs --details``) and ``history.json`` (``tap-history/2``): this session's
        whole kept history on the device, or from ``start`` (an ISO time) / the ``last``
        duration. A part that fails is reported and the rest are saved; the bundle is indexed
        in history. ``list`` (``long``, ``device``, ``newer_than`` a duration / ``since`` a time, ``as_json``) shows the
        bundles newest first; ``show NAME|ID`` its folder and files; ``clean NAME|ID`` (or
        ``older_than`` a duration, or ``all_captures``) deletes their files, never a file the
        agent did not save."""
        from ..captures import capture
        return capture(self, action, name, device, None if out is None else str(out), last=last, start=start,
            long=long, older_than=older_than, all_captures=all_captures, as_json=as_json, newer_than=newer_than, since=since)

    def history(self, action: str = "read", value: str | None = None, *, start: str | None = None, until: str | None = None,
                last: str | None = None, limit: int = 200, logs: bool = False, as_json: bool = False, details: bool = False,
                devices: Sequence[str] = (), packages: Sequence[str] = (), priority: str | None = None, tags: Sequence[str] = (),
                grep: str | None = None, actions: bool = True, driver_lines: bool = False, since_marker: str | None = None,
                until_marker: str | None = None, step: str | int | None = None, last_action: bool = False,
                kept: str | None = None, after: str | None = None, name: str | None = None, long: bool = False,
                save_screens: str | os.PathLike[str] | None = None) -> str:
        """What happened: the server's calls, crashes, ANRs and gaps (``logs`` or any log filter
        adds device logs), merged with this agent's steps and capture bundles, oldest first.

        One start: ``start`` (ISO time), ``last`` (a duration such as ``30s``), ``since_marker``,
        ``step`` (a cursor or id), ``last_action`` or ``after`` (the position a previous page
        printed); without one, the newest ``limit`` entries. ``until`` / ``until_marker`` end it.
        ``kept`` reads a kept range's entries. ``mark``/``redact`` with ``value`` act on this
        session's held devices instead; ``keep`` with ``value`` start|stop|list|clean and ``name``
        keeps a named range past the server's retention (``long``: list details). ``save_screens``
        writes the page's recorded screens (``record_screens``) to that directory."""
        from ..history import history
        return history(self, action, value, start=start, until=until, last=last, limit=limit, logs=logs, as_json=as_json, details=details,
            devices=devices, packages=packages, priority=priority, tags=tags, grep=grep, actions=actions, driver_lines=driver_lines,
            since_marker=since_marker, until_marker=until_marker, step=step, last_action=last_action, kept=kept, after=after, name=name, long=long,
            save_screens=save_screens)

    def map(self, action: str = "list", value: str | None = None, *, map_name: str | None = None, this_session: bool = False,
            from_screen: str | None = None, here: bool = False, package: str | None = None, device: str | None = None) -> str:
        """What the server's app maps know: the screens of an app and what led from one to the next,
        as tests, people and agents went. ``list`` the saved maps; ``show`` a map's screens, or one
        (``value``) with what it opens and the errors and changes it showed; ``path`` to the screen ``value``, from the launch, ``from_screen`` or ``here``;
        ``where`` the device is on the map; what a crawl left out (``blocked``); ``save`` this
        session's recorded screens under the name ``value``. ``map_name`` is needed only with
        several saved maps; ``this_session`` reads this session's own screens instead. Screens go by
        their names. Sends no input."""
        from ..maps import app_map
        return self._run(lambda: app_map(self, action, value, map_name=map_name, this_session=this_session, from_screen=from_screen,
                                         here=here, package=package, device=device))

    def _end_ended_histories(self) -> bool:
        """Stops each live step history whose held connection the server no longer has (an idle
        timeout, a daemon restart), so it is never shown or exported as live. False when the
        server could not be asked; a stopped history needs no server."""
        live = [row for row in self.records.list() if row["state"] == "recording"]
        if not live:
            return True
        try:
            current = {entry.id for entry in self.client.connections()}
        except (AgentError, TapError, OSError):
            return False
        for row in live:
            if row["connection_id"] not in current:
                with contextlib.suppress(RecordError):
                    self.records.stop(row["name"], row["session"], reason="connection ended")
        return True
