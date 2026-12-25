"""The parts on their own: the change detector, the screen store, the command and the output."""

from __future__ import annotations

import pathlib
import sys

from tap_e2e.proto import evidence_pb2 as evidence

from tap_test import files
from tap_test.attempts import ScreenStore
from tap_test.pytest_runner import PytestRunner, find_python
from tap_test.runner import Output

WATCHED = files.matcher(PytestRunner.watch)


def test_a_change_is_told_once_the_files_stand_still(tmp_path):
    apk = tmp_path / "app.apk"
    changes = files.Changes({})
    apk.write_bytes(b"1")
    assert changes.look(files.scan(tmp_path, WATCHED, [apk])) == set()
    apk.write_bytes(b"12")
    assert changes.look(files.scan(tmp_path, WATCHED, [apk])) == set(), "still being written"
    assert changes.look(files.scan(tmp_path, WATCHED, [apk])) == {str(apk)}
    assert changes.look(files.scan(tmp_path, WATCHED, [apk])) == set()
    apk.unlink()
    changes.look(files.scan(tmp_path, WATCHED, [apk]))
    assert changes.look(files.scan(tmp_path, WATCHED, [apk])) == {str(apk)}


def test_the_scan_leaves_environments_and_hidden_folders_out(tmp_path):
    for name in ("tests/test_a.py", "env/pyvenv.cfg", "env/lib/x.py", ".git/hook.py", "node_modules/a.py", "readme.md", "pytest.ini"):
        path = tmp_path / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.touch()
    assert {pathlib.Path(p).name for p in files.scan(tmp_path, WATCHED)} == {"test_a.py", "pytest.ini"}


def test_watch_patterns_name_files_in_folders():
    watched = files.matcher(["src/**/*.kt", "build.gradle.kts", "data/?.json"])
    for path in ("src/A.kt", "src/a/b/B.kt", "build.gradle.kts", "data/1.json"):
        assert watched.fullmatch(path), path
    for path in ("A.kt", "other/src/A.kt", "src/A.kts", "app/build.gradle.kts", "buildXgradle.kts", "data/12.json", "data/a/1.json"):
        assert not watched.fullmatch(path), path


def test_the_store_drops_what_was_not_looked_at_for_longest():
    store = ScreenStore(max_bytes=250)
    for name in ("a", "b"):
        store.put(evidence.GetEvidenceResponse(evidence=evidence.ScreenEvidence(evidence_id=name), jpeg=b"x" * 100))
    assert store.jpeg("a") == b"x" * 100
    store.put(evidence.GetEvidenceResponse(evidence=evidence.ScreenEvidence(evidence_id="c"), jpeg=b"x" * 100))
    assert "a" in store and "b" not in store and "c" in store and store.bytes <= 250
    store.drop(["a", "c"])
    assert store.bytes == 0 and store.jpeg("a") is None


def test_the_command_shown_is_the_one_to_type(tmp_path):
    runner = PytestRunner(tmp_path, "python", ("tests/e2e",), ("-m", "not slow"))
    assert runner.run(None, tmp_path).shown == "python -m pytest -m 'not slow' tests/e2e"
    # A chosen test takes the place of the paths, relative to where pytest starts.
    assert runner.run(["t/a.py::b"], tmp_path.parent).shown == "python -m pytest -m 'not slow' ../t/a.py::b"


def test_the_projects_environment_runs_its_tests(tmp_path):
    assert find_python(tmp_path, {}) == sys.executable
    python = tmp_path / ".venv" / "bin" / "python"
    python.parent.mkdir(parents=True)
    python.touch()
    assert find_python(tmp_path, {}) == str(python)
    assert find_python(tmp_path, {"VIRTUAL_ENV": str(tmp_path / "gone")}) == str(python)


def test_the_output_keeps_its_end():
    output = Output(limit=10)
    for piece in ("12345", "67890", "abc"):
        output.add(piece)
    assert output.text() == "67890abc" and output.cut
