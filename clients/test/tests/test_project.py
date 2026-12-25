"""The whole back end: real pytest runs of a small project, against a daemon without a device."""

from __future__ import annotations

import asyncio
import contextlib
import pathlib
import time

import pytest
from fakes import APP
from tap_e2e.proto import evidence_pb2 as evidence
from tap_e2e.proto import test_pb2 as outcomes

from tap_test._gen import test_ui_pb2 as pb
from tap_test.daemon import Daemon
from tap_test.project import Project, Refused, Unknown
from tap_test.pytest_runner import PytestRunner

CHECKOUT = "tests/test_checkout.py::test_checkout"
EXPIRED = "tests/test_checkout.py::test_expired_voucher"


@contextlib.asynccontextmanager
async def opened(runner, **options):
    """tap-test on a project: a folder of pytest tests, or a runner."""
    if isinstance(runner, pathlib.Path):
        runner = PytestRunner(runner)
    project = Project(runner, Daemon(), **options)
    await project.start()
    try:
        await until(lambda: project.phase == pb.PHASE_IDLE and not project.daemon_error)
        yield project
    finally:
        await project.close()


async def until(condition, timeout: float = 20.0) -> None:
    deadline = time.monotonic() + timeout
    while not condition():
        assert time.monotonic() < deadline, "timed out"
        await asyncio.sleep(0.02)


async def ran(project: Project, *test_ids: str) -> None:
    project.run(test_ids)
    await until(lambda: project.phase == pb.PHASE_IDLE)


def by_id(project: Project) -> dict[str, pb.TestItem]:
    return {item.id: item for item in project.state().tests}


def test_the_list_has_every_test_and_none_has_run(daemon, shop_project):
    async def scenario():
        async with opened(shop_project) as project:
            state = project.state()
            assert [item.id for item in state.tests] == [
                CHECKOUT, EXPIRED,
                "tests/test_checkout.py::TestPlain::test_no_device[1]", "tests/test_checkout.py::TestPlain::test_no_device[2]",
            ]
            first, *_, last = state.tests
            assert (first.file, first.line, first.group, first.uses_device) == ("tests/test_checkout.py", 7, "", True)
            assert (last.name, last.group, last.uses_device) == ("test_no_device[2]", "TestPlain", False)
            assert {item.outcome for item in state.tests} == {outcomes.TEST_OUTCOME_UNSPECIFIED}
            assert state.project == "shop-tests" and not state.runner_error and not state.apps

    asyncio.run(scenario())


def test_each_step_has_its_screens_and_the_line_that_made_it(daemon, shop_project):
    async def scenario():
        async with opened(shop_project, apps=[APP]) as project:
            await ran(project, CHECKOUT)
            await until(lambda: len(project.attempts[CHECKOUT].captures) == 5)
            assert by_id(project)[CHECKOUT].outcome == outcomes.TEST_OUTCOME_PASSED
            attempt = project.attempt(CHECKOUT)
            assert not attempt.external and list(attempt.serials) == ["phone-1"] and attempt.savable
            words = [call.command.WhichOneof("op") or call.app.operation for call in attempt.calls]
            assert words == ["cold_launch", "set_text", "tap", "tap", "wait_visible"]
            assert not attempt.running_calls
            _, _, apply, pay, _ = attempt.calls
            # The helper's line first, then the test's.
            assert [(at.file, at.line) for at in apply.source] == [("tests/pages.py", 6), ("tests/test_checkout.py", 10)]
            assert [(at.file, at.line) for at in pay.source] == [("tests/test_checkout.py", 11)]
            assert apply.target.touch_x == 910
            # The page finds the screens of a call by their ids, and the test's last one by its time.
            kept = {screen.info.evidence_id: screen for screen in attempt.screens}
            assert len(kept) == 5 and not any(screen.gone for screen in kept.values())
            before = pay.evidence.before_evidence_id
            assert kept[before].display_width == 1080
            assert [s.info.moment for s in attempt.screens].count(evidence.EVIDENCE_MOMENT_CLOSING) == 1
            screen = project.store.screen(before)
            assert screen is not None and "10 % off" in [node.text for node in screen.screen.nodes]
            assert project.store.jpeg(before)
            source = project.source(CHECKOUT, "tests/pages.py")
            assert "def apply_voucher" in source.text and not source.changed
            assert project.last_run is not None and project.last_run.exit_code == 0 and not project.last_run.stopped
            assert project.last_run.command.startswith(f"TAP_SCREENS={APP} ")
            assert project.last_run.command.endswith(f"-m pytest {CHECKOUT}")

    asyncio.run(scenario())


def test_a_failure_says_what_and_where_and_run_all_runs_the_rest(daemon, shop_project):
    async def scenario():
        async with opened(shop_project) as project:
            await ran(project)
            results = [item.outcome for item in project.state().tests]
            passed, failed = outcomes.TEST_OUTCOME_PASSED, outcomes.TEST_OUTCOME_FAILED
            assert results == [passed, failed, passed, passed]
            attempt = project.attempt(EXPIRED)
            assert attempt.failure.type == "WaitTimeoutError" and "apply_voucher(app" in attempt.failure_text
            assert [(at.file, at.line) for at in attempt.failure.source] == [("tests/test_checkout.py", 20)]
            await until(lambda: len(project.attempt(EXPIRED).screens) > 0)
            # Without an app named, only the failed call has a screen.
            failed_call = project.attempt(EXPIRED).calls[-1]
            assert failed_call.error.message
            assert failed_call.evidence.after_evidence_id in [s.info.evidence_id for s in project.attempt(EXPIRED).screens]
            plain = project.attempt("tests/test_checkout.py::TestPlain::test_no_device[1]")
            assert not plain.calls and not plain.savable
            assert project.last_run is not None and project.last_run.exit_code == 1

    asyncio.run(scenario())


def test_a_run_is_saved_as_a_file_with_the_code_it_ran(daemon, shop_project):
    async def scenario():
        async with opened(shop_project) as project:
            await ran(project)
            file = shop_project / "tests" / "test_checkout.py"
            file.write_text("# all new\n")
            name, html = await project.save(project.attempt(EXPIRED).id)
            assert (name, html) == ("test_expired_voucher.html", f"<!doctype html>{EXPIRED}".encode())
            request = daemon.saved[-1]
            assert request.outcome == outcomes.TEST_OUTCOME_FAILED and request.failure.type == "WaitTimeoutError"
            assert "apply_voucher(app" in request.failure_text
            # The test comes first, then the helper; neither the other test nor what the file became.
            assert [(e.file, e.first_line) for e in request.sources] == [("tests/test_checkout.py", 15), ("tests/pages.py", 4)]
            assert request.sources[0].text.startswith("def test_expired_voucher(tap_device):")
            with pytest.raises(Unknown):
                await project.save("absent")
            with pytest.raises(Refused):
                await project.save(project.attempt("tests/test_checkout.py::TestPlain::test_no_device[1]").id)

    asyncio.run(scenario())


def test_stop_lets_the_test_give_its_device_back(daemon, shop_project):
    (shop_project / "tests" / "test_slow.py").write_text(
        "import time\ndef test_slow(tap_device):\n    tap_device.press_back()\n    time.sleep(60)\n"
    )
    slow = "tests/test_slow.py::test_slow"

    async def scenario():
        async with opened(shop_project) as project:
            project.run([slow])
            await until(lambda: slow in project.attempts and len(project.attempts[slow].calls) == 1)
            assert by_id(project)[slow].activity == pb.ACTIVITY_RUNNING
            with pytest.raises(Refused):
                project.run([CHECKOUT])
            started = time.monotonic()
            project.stop()
            assert project.phase == pb.PHASE_STOPPING
            await until(lambda: project.phase == pb.PHASE_IDLE)
            assert time.monotonic() - started < 5
            assert by_id(project)[slow].outcome in (outcomes.TEST_OUTCOME_FAILED, outcomes.TEST_OUTCOME_INCOMPLETE)
            assert by_id(project)[slow].activity == pb.ACTIVITY_NONE
            assert project.last_run is not None and project.last_run.stopped
        assert any(a.HasField("device_detached") for a in daemon.activities)
        assert daemon.closed, "the runner closed its connection itself"

    asyncio.run(scenario())


def test_closing_tap_test_stops_the_run(daemon, shop_project):
    (shop_project / "tests" / "test_slow.py").write_text("import time\ndef test_slow(tap_device): time.sleep(60)\n")

    async def scenario():
        async with opened(shop_project) as project:
            project.run(["tests/test_slow.py::test_slow"])
            await until(lambda: any(a.HasField("test_started") for a in daemon.activities))
        assert any(a.HasField("device_detached") for a in daemon.activities)

    asyncio.run(scenario())


def test_a_saved_file_runs_the_chosen_tests_and_marks_the_others_outdated(daemon, shop_project):
    file = shop_project / "tests" / "test_checkout.py"

    async def scenario():
        async with opened(shop_project) as project:
            await ran(project)
            assert not any(item.outdated for item in project.state().tests)
            project.set_on_change(CHECKOUT, True)
            before = project.attempts[CHECKOUT]
            file.write_text("# moved down\n" + file.read_text())
            await until(lambda: project.attempts[CHECKOUT] is not before and project.phase == pb.PHASE_IDLE)
            assert project.last_run is not None and project.last_run.on_change and project.last_run.selected == 1
            tests = by_id(project)
            assert tests[CHECKOUT].line == 8 and not tests[CHECKOUT].outdated
            assert tests[EXPIRED].outdated and tests[EXPIRED].outcome == outcomes.TEST_OUTCOME_FAILED
            # The page shows the code a result belongs to, not what it became.
            old = project.source(EXPIRED, "tests/test_checkout.py")
            assert old.changed and not old.text.startswith("# moved down")

            # A file that does not load says so; its tests and their results stay.
            file.write_text("import nothing_like_this\n")
            await until(lambda: len(project.collect_errors) == 1 and project.phase == pb.PHASE_IDLE)
            assert "nothing_like_this" in project.collect_errors[0].text
            assert by_id(project)[CHECKOUT].outcome == outcomes.TEST_OUTCOME_PASSED and by_id(project)[CHECKOUT].outdated

    asyncio.run(scenario())


def test_a_run_from_a_terminal_appears_too(daemon, shop_project):
    async def scenario():
        async with opened(shop_project) as project:
            command = PytestRunner(shop_project)
            process = await asyncio.create_subprocess_exec(
                command.python, "-m", "pytest", "-q", CHECKOUT, cwd=shop_project, stdout=asyncio.subprocess.DEVNULL
            )
            assert await process.wait() == 0
            await until(lambda: CHECKOUT in project.attempts and not project.attempts[CHECKOUT].running)
            attempt = project.attempt(CHECKOUT)
            assert attempt.external and len(attempt.calls) == 5 and attempt.outcome == outcomes.TEST_OUTCOME_PASSED
        # Opened later, tap-test still learns of it from the daemon.
        async with opened(shop_project) as later:
            await until(lambda: CHECKOUT in later.attempts)
            assert len(later.attempt(CHECKOUT).calls) == 5

    asyncio.run(scenario())


def test_tests_of_another_project_do_not_appear(daemon, shop_project, tmp_path):
    other = tmp_path / "other"
    other.mkdir()
    (other / "pytest.ini").write_text("[pytest]\n")
    (other / "test_other.py").write_text("def test_other(tap_device): tap_device.press_back()\n")

    async def scenario():
        async with opened(shop_project) as project:
            process = await asyncio.create_subprocess_exec(
                PytestRunner(other).python, "-m", "pytest", "-q", cwd=other, stdout=asyncio.subprocess.DEVNULL
            )
            assert await process.wait() == 0
            await asyncio.sleep(0.3)
            assert not project.attempts and len(project.items) == 4

    asyncio.run(scenario())


def test_started_below_the_root_the_ids_still_name_the_tests(daemon, shop_project):
    async def scenario():
        async with opened(shop_project / "tests") as project:
            assert CHECKOUT in project.items and project.root == shop_project
            await ran(project, CHECKOUT)
            assert by_id(project)[CHECKOUT].outcome == outcomes.TEST_OUTCOME_PASSED

    asyncio.run(scenario())


def test_a_runner_that_cannot_run_says_why(daemon, shop_project, tmp_path):
    (shop_project / "pytest.ini").write_text("[pytest]\naddopts = --no-such-option\n")

    async def scenario():
        async with opened(shop_project) as project:
            assert "--no-such-option" in project.runner_error
        async with opened(PytestRunner(shop_project, str(tmp_path / "none"))) as project:
            assert "did not start" in project.runner_error

    asyncio.run(scenario())


def test_the_page_can_name_only_tests_and_apps(daemon, shop_project):
    (shop_project / "secret.txt").write_text("secret")

    async def scenario():
        async with opened(shop_project) as project:
            with pytest.raises(Unknown):
                project.run(["--pdb"])
            with pytest.raises(ValueError, match="not an app package"):
                project.set_apps(["com.example.shop; rm -rf"])
            for name in ("secret.txt", "../outside.py", "/etc/passwd", "tests"):
                with pytest.raises(Unknown):
                    project.source("", name)
            project.set_apps([APP, APP])
            assert project.apps == [APP]

    asyncio.run(scenario())
