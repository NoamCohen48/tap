"""The code and the name a runner gives to the file of a run."""
from __future__ import annotations

from tap_e2e._gen import event_log_pb2
from tap_e2e.run_files import excerpts, file_name

PAGES = "\n".join(["import x", "", "@fast", "def sign_in(app):", "    app.tap()", "    app.type()", "", "def other():", "    pass"])


def at(file: str, line: int) -> event_log_pb2.SourceLocation:
    return event_log_pb2.SourceLocation(file=file, line=line)


def test_the_whole_function_is_given_once_and_the_first_place_comes_first():
    java = "\n".join(f"line {n}" for n in range(1, 101))
    found = excerpts({"A.java": java, "pages.py": PAGES}, [at("pages.py", 9), at("A.java", 50), at("pages.py", 5), at("pages.py", 6)])
    assert [(e.file, e.first_line, e.text.count("\n") + 1) for e in found] == [("pages.py", 8, 2), ("pages.py", 3, 4), ("A.java", 35, 31)]
    assert found[1].text.startswith("@fast\ndef sign_in")


def test_places_near_each_other_are_one_excerpt():
    text = "\n".join(str(n) for n in range(1, 101))
    (only,) = excerpts({"a.kt": text}, [at("a.kt", 20), at("a.kt", 45)])
    assert (only.first_line, only.text.split("\n")[-1]) == (5, "60")


def test_what_cannot_be_shown_is_left_out():
    assert excerpts({"broken.py": "def (:\n"}, [at("broken.py", 1), at("broken.py", 40), at("absent.py", 1)])[0].text == "def (:\n"
    assert excerpts({}, [at("a.py", 1)]) == []
    huge = {"a.txt": "x" * 1_100_000, "b.txt": "y"}
    assert [e.file for e in excerpts(huge, [at("a.txt", 1), at("b.txt", 1)])] == ["b.txt"]


def test_a_file_name_every_system_takes():
    assert file_name("test_pay[visa/€ 5]") == "test_pay-visa-5.html"
    assert file_name("../..") == "test.html"
