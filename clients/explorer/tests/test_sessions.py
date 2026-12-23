from __future__ import annotations

import pytest
from tap_e2e.proto import AppCall, HistoryDeath, HistoryEntry, LoggedEvent

from tap_explorer import __version__
from tap_explorer.cli import main
from tap_explorer.service import sessions


def call(
    connection: str, at_ms: int, serial: str = "", app: AppCall | None = None
) -> HistoryEntry:
    """One kept call."""
    return HistoryEntry(
        source_id=connection,
        received_at_ms=at_ms,
        call=LoggedEvent(serial=serial, app=app),
    )


def test_sessions_are_connections_by_their_newest_call():
    found = sessions(
        [
            call("new", 900, "phone"),
            HistoryEntry(source_id="log", received_at_ms=850, death=HistoryDeath()),
            call("old", 800, "tablet"),
            call(
                "new", 700, "tablet", AppCall(operation="launch", package_name="a.shop")
            ),
            call(
                "new", 600, "phone", AppCall(operation="launch", package_name="a.shop")
            ),
            call(
                "new",
                500,
                "phone",
                AppCall(operation="clear_data", package_name="a.other"),
            ),
        ]
    )
    assert [one.connection_id for one in found] == ["new", "old"]
    assert found[0].last_call_at_ms == 900
    assert list(found[0].serials) == ["phone", "tablet"]
    assert list(found[0].packages) == ["a.shop"]


def test_version(capsys: pytest.CaptureFixture[str]):
    with pytest.raises(SystemExit) as exited:
        main(["--version"])
    assert exited.value.code == 0
    assert capsys.readouterr().out.strip() == f"tap-explorer {__version__}"


@pytest.mark.parametrize("arguments", [[], ["open", "--port", "70000"]])
def test_wrong_arguments_exit_with_usage(
    arguments: list[str], capsys: pytest.CaptureFixture[str]
):
    with pytest.raises(SystemExit) as exited:
        main(arguments)
    assert exited.value.code == 2
    assert "usage: tap-explorer" in capsys.readouterr().err
