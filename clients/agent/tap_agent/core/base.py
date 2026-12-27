"""What every part of the agent stands on: the client, the held session, its devices and a target's element."""

from __future__ import annotations

import contextlib
import os
import pathlib
from collections.abc import Callable, Iterator
from typing import TypeVar

from tap_e2e import (  # pyright: ignore[reportMissingImports]
    ConnectionEntry,
    Device,
    Element,
    FailureReason,
    ServerError,
    TapClient,
    TapConnection,
    TapError,
)

from .. import project
from ..records import RecordError, RecordStore
from ..step_capture import CURRENT, lost_answer, may_have_run, one_step, sent_nothing
from ..targets import Target, UsageError, parse_target
from .common import EXIT_NO_DAEMON, EXIT_USAGE, MAY_HAVE_RUN, AgentError, _hint

T = TypeVar("T")


class AgentBase:
    """The session, the client and the lookups of one agent; see :class:`~tap_agent.core.Agent`."""

    def __init__(
        self,
        session: str | None = None,
        *,
        client: TapClient | None = None,
        out_dir: str | os.PathLike[str] | None = None,
    ):
        self.session = session or os.environ.get("TAP_AGENT_SESSION") or project.session_name()
        self._client = client
        self._owns_client = client is None
        self.out_dir = pathlib.Path(out_dir or os.environ.get("TAP_AGENT_DIR") or ".tap/agent")
        self.records = RecordStore(self.out_dir / "records")

    @property
    def client(self) -> TapClient:
        client = self._client  # another thread may forget it between a check and a return
        if client is None:
            try:
                client = self._client = TapClient.create()
            except TapError as error:
                raise AgentError(f"{error}", EXIT_NO_DAEMON) from error
        return client

    def _forget_client(self) -> None:
        """Makes the next step look the server up again. A server that was restarted has another
        port and token, which a long-lived agent (the MCP server) must not miss. The old client is
        not closed: a step of another thread may still be using it."""
        if self._owns_client:
            self._client = None

    def close(self) -> None:
        client = self._client
        if client is not None and self._owns_client:
            client.close()
            self._client = None

    @contextlib.contextmanager
    def _errors(self) -> Iterator[None]:
        try:
            with one_step():
                yield
        except AgentError as error:
            if error.exit_code == EXIT_NO_DAEMON:
                self._forget_client()
            raise
        except UsageError as error:
            raise AgentError(str(error), EXIT_USAGE) from error
        except RecordError as error:
            raise AgentError(str(error)) from error
        except ServerError as error:
            if lost_answer(error):
                self._forget_client()
                raise AgentError(
                    f"no answer from the tap daemon ({error.code}); is it running? `tap start`" + (MAY_HAVE_RUN if may_have_run(error) else ""),
                    EXIT_NO_DAEMON,
                ) from error
            if error.reason is FailureReason.UNAUTHENTICATED:
                self._forget_client()
            raise AgentError(_hint(error) + (MAY_HAVE_RUN if may_have_run(error) else "")) from error
        except TapError as error:
            evidence_id = getattr(error, "evidence_id", None)
            seen = f"\n`evidence {evidence_id}` shows the screen as it was when this failed" if evidence_id else ""
            raise AgentError(_hint(error) + (MAY_HAVE_RUN if may_have_run(error) else "") + seen) from error
        except OSError as error:
            raise AgentError(str(error)) from error

    def _run(self, step: Callable[[], T]) -> T:
        with self._errors():
            return step()

    def _control_failed(self, verb: str, action: str, error: Exception, *, stops: bool = True) -> AgentError:
        """A failed start or stop of something that runs on the device. Unlike an input, it can be
        looked at only by its other half, so the error names that (``stops``: a stop reaches it)."""
        if lost_answer(error):
            self._forget_client()
            if action == "stop":
                unknown = "it may have stopped already: do not repeat it blindly"
            else:
                unknown = "it may be running: " + (f"`{verb} stop` ends it" if stops else "it ends by itself")
            return AgentError(f"no answer from the tap daemon to {verb} {action}; does the daemon run? `tap start`\n{unknown}", EXIT_NO_DAEMON)
        detail = _hint(error) if isinstance(error, TapError) else str(error)
        refused = sent_nothing(error)
        return AgentError(f"{verb} {action} failed: {detail}" + ("" if refused else f"; do not repeat {action} automatically"))

    def _held(self) -> ConnectionEntry | None:
        return next(
            (c for c in self.client.connections() if c.hold is not None and c.name == self.session),
            None,
        )

    def _connection(self) -> TapConnection:
        entry = self._held()
        if entry is None:
            others = sorted(repr(c.name) for c in self.client.connections() if c.hold is not None)
            raise AgentError(f"no session {self.session!r}; start one with `attach <serial>`"
                             + (f"\nother sessions, which may be another agent's: {', '.join(others)}" if others else ""))
        return TapConnection(self.client, entry.id, name=entry.name, hold=entry.hold)

    def _attached(self, serial: str) -> bool:
        """Whether the session still holds ``serial``."""

        def step() -> bool:
            entry = self._held()
            return entry is not None and any(d.serial == serial for d in entry.attached_devices)

        return self._run(step)

    def _session_devices(self) -> list[Device] | None:
        """The held session's devices; None when there is no session."""
        entry = self._held()
        return None if entry is None else TapConnection(self.client, entry.id, name=entry.name, hold=entry.hold).attached_devices()

    def _device(self, serial: str | None) -> Device:
        devices = self._connection().attached_devices()
        if serial:
            for device in devices:
                if device.serial == serial:
                    return self._selected_device(device)
            raise AgentError(f"{serial} is not attached to session {self.session!r}; `attach {serial}`")
        if not devices:
            raise AgentError(f"session {self.session!r} has no device; `attach <serial>`")
        if len(devices) > 1:
            serials = ", ".join(d.serial for d in devices)
            raise AgentError(f"session {self.session!r} has several devices ({serials}); pass --device", EXIT_USAGE)
        return self._selected_device(devices[0])

    @staticmethod
    def _selected_device(device: Device) -> Device:
        capture = CURRENT.get()
        if capture is not None:
            capture.device(device.serial, device.owner_connection.id, device.attached_device_id)
        return device

    @staticmethod
    def _element(device: Device, target: str | Target, *, slot: str = "target") -> tuple[Element, str]:
        """The target as an element: a ref's selector on the whole screen (it already names the
        node's package when that is needed), a written selector in ``pkg``'s nodes or else on
        the whole screen."""
        parsed = parse_target(target) if isinstance(target, str) else target
        if parsed.ref:
            element = device.screen.element(device.resolve_ref(parsed.ref))
        else:
            assert parsed.selector is not None
            scope = device.app(parsed.package) if parsed.package else device.screen
            element = scope.element(parsed.selector)
        capture = CURRENT.get()
        if capture is not None:
            capture.target(slot, element.selector)
        return element, parsed.describe()
