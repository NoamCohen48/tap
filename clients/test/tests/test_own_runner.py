"""A project whose tests are not pytest's: ``tap-test.toml`` and the runner it names."""

from __future__ import annotations

import asyncio
import json
import os
import pathlib
import re
import signal
import sys
import time

import pytest
from tap_e2e.proto import test_pb2 as outcomes
from test_project import by_id, opened, ran, until

from tap_test import config, events
from tap_test._gen import test_ui_pb2 as pb
from tap_test.cli import main
from tap_test.project import Unknown

DOCUMENTED = pathlib.Path(__file__).parents[3] / "docs" / "test" / "runners.md"
CART = """\
import unittest


class CartTest(unittest.TestCase):
    def test_empty(self):
        self.assertEqual(0, len([]))

    def test_total(self):
        self.assertEqual(3, 1 + 1)

    @unittest.skip("no network")
    def test_order(self):
        pass
"""
# Has a device as a plugin would, and says so to the server.
ON_A_DEVICE = """\
import json, os, sys
import tap_e2e
from tap_e2e.proto import test_pb2

def tell(type, **fields):
    with open(os.environ["TAP_TEST_EVENTS"], "a") as file:
        file.write(json.dumps({"type": type, **fields}) + "\\n")

if sys.argv[1] == "list":
    tell("test", id="press back")
    tell("listed")
else:
    tell("start", id="press back")
    with tap_e2e.TapClient.create() as client, client.connect("runner") as connection:
        with connection.attach_device("phone-1") as device:
            begun = client._tests.BeginTest(test_pb2.BeginTestRequest(
                client_connection_id=connection.id, attached_device_ids=[device.attached_device_id],
                test=test_pb2.TestIdentity(id="press back", project=os.getcwd()),
            ))
            device.press_back()
            client._tests.EndTest(test_pb2.EndTestRequest(
                client_connection_id=connection.id, test_attempt_id=begun.test_attempt_id,
                outcome=test_pb2.TEST_OUTCOME_PASSED,
            ))
    tell("finish", id="press back", outcome="passed")
"""


def own(directory: pathlib.Path, script: str, watch: str = "['**/*.py']") -> config.CommandRunner:
    """The project in ``directory`` with this Python script as its runner."""
    (directory / "run-tests").write_text(script)
    (directory / config.NAME).write_text(f"[runner]\ncommand = ['{sys.executable}', 'run-tests']\nwatch = {watch}\n")
    runner = config.load(directory)
    assert runner is not None
    return runner


def test_the_documented_runner_lists_runs_and_reruns(daemon, tmp_path, monkeypatch):
    # Python takes a file saved twice in a second, with the same size, for unchanged.
    monkeypatch.setenv("PYTHONDONTWRITEBYTECODE", "1")
    script = re.search(r"```python\n(.*?)```", DOCUMENTED.read_text("utf-8"), re.DOTALL)
    assert script is not None
    cart = tmp_path / "test_cart.py"
    cart.write_text(CART)
    empty, order, total = (f"test_cart.CartTest.test_{name}" for name in ("empty", "order", "total"))

    async def scenario():
        async with opened(own(tmp_path, script[1])) as project:
            tests = by_id(project)
            assert list(tests) == [empty, order, total] and not project.runner_error
            assert (tests[total].name, tests[total].group, tests[total].file, tests[total].line) == (
                "test_total", "CartTest", "test_cart.py", 8
            )
            await ran(project)
            assert [item.outcome for item in project.state().tests] == [
                outcomes.TEST_OUTCOME_PASSED, outcomes.TEST_OUTCOME_SKIPPED, outcomes.TEST_OUTCOME_FAILED
            ]
            failed = project.attempt(total)
            assert failed.failure.message == "3 != 2" and "line 9, in test_total" in failed.failure_text
            assert project.attempt(order).failure_text == "no network"
            assert "Ran 3 tests" in project.output.text()
            assert project.last_run is not None and project.last_run.command == f"{sys.executable} run-tests run"

            project.set_on_change(total, True)
            cart.write_text(CART.replace("1 + 1", "1 + 2"))
            await until(lambda: by_id(project)[total].outcome == outcomes.TEST_OUTCOME_PASSED)
            await until(lambda: project.phase == pb.PHASE_IDLE)
            assert project.last_run.command.endswith(f"run-tests run {total}") and by_id(project)[empty].outdated

            cart.write_text("import nothing_like_this\n")
            await until(lambda: bool(project.runner_error))
            assert "nothing_like_this" in project.runner_error and total in project.items

    asyncio.run(scenario())


def test_a_runner_that_tells_the_server_gets_steps(daemon, tmp_path):
    async def scenario():
        async with opened(own(tmp_path, ON_A_DEVICE)) as project:
            await ran(project, "press back")
            await until(lambda: bool(project.attempt("press back").steps))
            attempt = project.attempt("press back")
            assert attempt.outcome == outcomes.TEST_OUTCOME_PASSED and not attempt.external
            assert [step.event.command.WhichOneof("op") for step in attempt.steps] == ["press_key"]

    asyncio.run(scenario())


def test_the_documented_runner_tells_every_way_to_fail(daemon, tmp_path):
    script = re.search(r"```python\n(.*?)```", DOCUMENTED.read_text("utf-8"), re.DOTALL)
    assert script is not None
    (tmp_path / "test_ways.py").write_text("""\
import unittest


class Ways(unittest.TestCase):
    def test_parts(self):
        for part in (1, 2):
            with self.subTest(part=part):
                self.assertEqual(1, part)

    @unittest.expectedFailure
    def test_works_again(self):
        pass


class NoClass(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        raise RuntimeError("no server")

    def test_never(self):
        pass
""")

    async def scenario():
        async with opened(own(tmp_path, script[1])) as project:
            await ran(project)
            assert not project.runner_error
            assert {i.name: i.outcome for i in project.state().tests} == dict.fromkeys(
                ("test_never", "test_parts", "test_works_again"), outcomes.TEST_OUTCOME_FAILED
            )
            said = {i.name: project.attempt(i.id).failure.message for i in project.state().tests}
            assert "part=2" in said["test_parts"] and "2" in said["test_parts"]
            assert said["test_never"] == "no server" and said["test_works_again"] == "It was expected to fail"

    asyncio.run(scenario())


# Lists and runs what the files "list" and "run" hold: whole event files.
RECORDED = """\
import os, shutil, sys
shutil.copyfileobj(open(sys.argv[1]), open(os.environ["TAP_TEST_EVENTS"], "a"))
"""


def told(path: pathlib.Path, *lines: dict) -> None:
    path.write_text("".join(json.dumps(line) + "\n" for line in lines))


def test_a_report_at_the_end_and_tests_found_while_running(daemon, tmp_path):
    (tmp_path / "cart_test.go").write_text("package cart\n")
    (tmp_path / "notes.txt").write_text("not a test's")
    told(
        tmp_path / "list", *({"type": "test", "id": each, "file": "cart_test.go"} for each in "abc"), {"type": "listed"}
    )
    told(
        tmp_path / "run",
        {"type": "finish", "id": "a", "outcome": "failed", "message": "3 != 2", "duration_ms": 1500},
        {"type": "finish", "id": "b", "outcome": "passed"},
        {"type": "test", "id": "b[1]", "name": "first case", "file": "cart_test.go"},
        {"type": "start", "id": "b[1]"},
        {"type": "finish", "id": "b[1]", "outcome": "passed"},
    )

    async def scenario():
        async with opened(own(tmp_path, RECORDED, "['*.go']")) as project:
            await ran(project)
            tests = by_id(project)
            assert (tests["a"].outcome, tests["a"].duration_ms) == (outcomes.TEST_OUTCOME_FAILED, 1500)
            assert project.attempt("a").failure.message == "3 != 2"
            assert (tests["b"].outcome, tests["b"].duration_ms) == (outcomes.TEST_OUTCOME_PASSED, 0)
            assert (tests["b[1]"].name, tests["b[1]"].file) == ("first case", "cart_test.go")
            assert "(exit 0) and 1 of 3 tests did not run" in project.runner_error
            # Whatever the language, but not just any file.
            assert project.source("a", "cart_test.go").text == "package cart\n"
            with pytest.raises(Unknown):
                project.source("a", "notes.txt")

    asyncio.run(scenario())


def test_a_list_that_fails_keeps_the_tests(daemon, tmp_path):
    a, b = ({"type": "test", "id": each, "file": f"cart/{each}_test.go"} for each in "ab")
    listed = {"type": "listed"}

    async def scenario():
        async with opened(own(tmp_path, RECORDED)) as project:
            async def relisted(*lines: dict) -> list[str]:
                told(tmp_path / "list", *lines)
                project.refresh()
                await until(lambda: project.phase == pb.PHASE_IDLE)
                return sorted(project.items)

            assert await relisted(a, b, listed) == ["a", "b"]
            # Broken off, though it tells of an error.
            assert await relisted(a, {"type": "collect_error", "file": "x", "text": "bad"}) == ["a", "b"]
            assert "gave no full list" in project.runner_error and project.collect_errors[0].text == "bad"
            # A compiler that names a folder, then one that names the file.
            assert await relisted({"type": "collect_error", "file": "cart", "text": "bad"}, listed) == ["a", "b"]
            assert await relisted({"type": "collect_error", "file": b["file"], "text": "bad"}, listed) == ["b"]
            assert await relisted(a, listed) == ["a"]

    asyncio.run(scenario())


def test_another_root_does_not_move_what_is_watched(daemon, tmp_path):
    folder = tmp_path / "runner"
    folder.mkdir()
    told(folder / "list", {"type": "session", "root": "../app"}, {"type": "test", "id": "a"}, {"type": "listed"})

    async def scenario():
        async with opened(own(folder, RECORDED, "['*.cfg']")) as project:
            assert project.root == tmp_path / "app"
            before = project.changed_ms
            await asyncio.sleep(0.6)
            (folder / "new.cfg").touch()
            await until(lambda: project.changed_ms > before)

    asyncio.run(scenario())


def test_what_the_runner_leaves_behind_is_not_waited_for_but_stop_ends_it(daemon, tmp_path, monkeypatch):
    monkeypatch.setattr("tap_test.runner.STOP_GRACE_S", 0.5)
    script = """\
import json, os, subprocess, sys, time
events = open(os.environ["TAP_TEST_EVENTS"], "a", buffering=1)
if sys.argv[1] == "list":
    events.write('{"type": "test", "id": "leaves"}\\n{"type": "test", "id": "stays"}\\n{"type": "listed"}\\n')
else:
    child = "import signal, time; signal.signal(signal.SIGINT, signal.SIG_IGN); print('ready', flush=True); time.sleep(30)"
    process = subprocess.Popen([sys.executable, "-c", child])
    open("child", "w").write(str(process.pid))
    events.write(json.dumps({"type": "start", "id": sys.argv[2]}) + "\\n")
    if sys.argv[2] == "stays":
        time.sleep(60)
    events.write('{"type": "finish", "id": "leaves", "outcome": "passed"}\\n')
"""

    async def scenario():
        async with opened(own(tmp_path, script)) as project:
            started = time.monotonic()
            await ran(project, "leaves")
            assert time.monotonic() - started < 8
            assert by_id(project)["leaves"].outcome == outcomes.TEST_OUTCOME_PASSED
            left = int((tmp_path / "child").read_text())
            os.kill(left, signal.SIGKILL)  # still there, and ours to end

            project.run(["stays"])
            await until(lambda: "ready" in project.output.text() and "stays" in project.attempts)
            child = int((tmp_path / "child").read_text())
            started = time.monotonic()
            project.stop()
            await until(lambda: project.phase == pb.PHASE_IDLE)
            assert time.monotonic() - started < 8
            with pytest.raises(ProcessLookupError):
                os.kill(child, 0)

    asyncio.run(scenario())


def test_output_is_read_whole_across_its_pieces(daemon, tmp_path):
    script = """\
import os, sys
open(os.environ["TAP_TEST_EVENTS"], "a").write('{"type": "test", "id": "a"}\\n{"type": "listed"}\\n' if sys.argv[1] == "list"
    else '{"type": "finish", "id": "a", "outcome": "passed"}\\n')
sys.stdout.buffer.write(b"x" + "é".encode() * 200_000)
"""

    async def scenario():
        async with opened(own(tmp_path, script)) as project:
            await ran(project)
            assert project.output.text() == "x" + "é" * 200_000

    asyncio.run(scenario())


def test_stop_interrupts_what_the_runner_started_too(daemon, tmp_path):
    script = """\
import json, os, subprocess, sys
events = open(os.environ["TAP_TEST_EVENTS"], "a")
if sys.argv[1] == "list":
    events.write('{"type": "test", "id": "a"}\\n{"type": "listed"}')  # the last line without its end
else:
    events.write('{"type": "start", "id": "a"}\\n')
    events.flush()
    child = "import time\\ntry: time.sleep(60)\\nexcept KeyboardInterrupt: open('cleaned', 'w')"
    process = subprocess.Popen([sys.executable, "-c", child])
    try: process.wait()
    except KeyboardInterrupt: process.wait()
"""

    async def scenario():
        async with opened(own(tmp_path, script)) as project:
            assert list(project.items) == ["a"] and not project.runner_error
            project.run(["a"])
            await until(lambda: "a" in project.attempts)
            await asyncio.sleep(0.5)  # the child is in its try
            started = time.monotonic()
            project.stop()
            await until(lambda: project.phase == pb.PHASE_IDLE)
            assert time.monotonic() - started < 5 and (tmp_path / "cleaned").exists()
            assert by_id(project)["a"].outcome == outcomes.TEST_OUTCOME_INCOMPLETE

    asyncio.run(scenario())


@pytest.mark.parametrize(
    ("script", "said"),
    [
        ("print('boom')", "gave no full list (exit 0):\nboom"),
        ("import os; open(os.environ['TAP_TEST_EVENTS'], 'w').write('{\"type\": \"tset\"}\\n')", "type is 'tset'"),
    ],
)
def test_a_runner_that_does_not_do_its_part_says_why(daemon, tmp_path, script, said):
    async def scenario():
        async with opened(own(tmp_path, script)) as project:
            assert said in project.runner_error and config.NAME in project.runner_error

    asyncio.run(scenario())


def test_events_are_checked():
    assert events.read('{"type": "test", "id": "a", "line": 3}') == events.Test("a", line=3)
    assert events.read('{"type": "test", "id": "a", "name": "\\ud800"}') == events.Test("a", name="?")
    for line, said in {
        "[]": "not a JSON object",
        '{"id": "a"}': "type is None",
        '{"type": ["test"], "id": "a"}': "type is",
        '{"type": "test"}': "needs id",
        '{"type": "start", "id": ""}': "needs id",
        '{"type": "test", "id": "a", "nmae": "b"}': "no field 'nmae'",
        '{"type": "test", "id": "a", "line": true}': "'line' is not int",
        '{"type": "test", "id": "a", "line": -1}': "'line' is out of range",
        '{"type": "test", "id": "a", "file": null}': "'file' is not str",
        '{"type": "test", "id": "a\\u0000"}': "NUL",
        '{"type": "session", "apps": [1]}': "'apps' is not list[str]",
        '{"type": "finish", "id": "a", "outcome": "ok"}': "not one of passed, failed, skipped",
    }.items():
        with pytest.raises(events.BadEvent, match=re.escape(said)):
            events.read(line)


def test_the_file_is_checked(tmp_path, monkeypatch, capsys):
    assert config.load(tmp_path) is None
    for text, said in {
        "runner = 1": "one table",
        "[runner]\ncommand = ['a']\n[other]": "one table",
        "[runner": "tap-test.toml",
        "[runner]": "command must be a list",
        "[runner]\ncommand = './run'": "command must be a list",
        "[runner]\ncommand = ['a']\nwatch = ['../app/*.kt']": "--also-watch",
        "[runner]\ncommand = ['a']": "watch must be a list",
        "[runner]\ncommand = ['a']\nwatched = ['*.kt']": "no 'watched'",
    }.items():
        (tmp_path / config.NAME).write_text(text)
        with pytest.raises(config.BadConfig, match=re.escape(said)):
            config.load(tmp_path)
    (tmp_path / config.NAME).write_text("[runner]\ncommand = ['a']\nwatch = ['src/**/*.kt']")
    runner = config.load(tmp_path)
    assert runner is not None and runner.watch == ("src/**/*.kt",)
    # Only this folder's file, and pytest's arguments are not dropped in silence.
    (tmp_path / "below").mkdir()
    assert config.load(tmp_path / "below") is None
    monkeypatch.chdir(tmp_path)
    for words in (["ui", "tests"], ["ui", "--", "-x"], ["ui", "--python", "python3"]):
        with pytest.raises(SystemExit):
            main(words)
        assert "for pytest" in capsys.readouterr().err
