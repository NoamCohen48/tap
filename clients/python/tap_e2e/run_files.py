"""What a runner adds to the file of a test's run (``TestService.SaveTest``): the code its calls came
from, which the server cannot read, and a name for the file. Experimental, for tools that run tests."""
from __future__ import annotations

import ast
import re
from bisect import insort
from collections.abc import Iterable, Mapping

from ._gen import event_log_pb2, test_pb2

# The server takes 500 excerpts and 1 MiB of text.
_MAX_EXCERPTS = 500
_MAX_BYTES = 1_000_000
_AROUND = 15
_MAX_FUNCTION = 200


def excerpts(
    files: Mapping[str, str], places: Iterable[event_log_pb2.SourceLocation]
) -> list[test_pb2.SourceExcerpt]:
    """The code around ``places``, from ``files`` (path to text): of Python the whole function, else the
    lines nearby. The one that holds the first place comes first; a file that is not given is left out."""
    functions: dict[str, list[tuple[int, int]]] = {}
    lines: dict[str, list[str]] = {}
    spans: dict[str, list[tuple[int, int]]] = {}
    first: tuple[str, int] | None = None
    for place in places:
        file, line = place.file, place.line
        if file not in files:
            continue
        if file not in lines:
            lines[file] = files[file].split("\n")
            functions[file] = _functions(files[file]) if file.endswith(".py") else []
        if not 1 <= line <= len(lines[file]):
            continue
        first = first or (file, line)
        if not any(start <= line <= end for start, end in spans.get(file, [])):
            insort(spans.setdefault(file, []), _span(line, functions[file], len(lines[file])))
    found: list[test_pb2.SourceExcerpt] = []
    for file, wanted in spans.items():
        for start, end in _merged(wanted):
            found.append(test_pb2.SourceExcerpt(file=file, first_line=start, text="\n".join(lines[file][start - 1:end])))
    if first is not None:
        found.sort(key=lambda e: not (e.file == first[0] and 0 <= first[1] - e.first_line <= e.text.count("\n")))
    kept: list[test_pb2.SourceExcerpt] = []
    left = _MAX_BYTES
    for excerpt in found[:_MAX_EXCERPTS]:
        size = len(excerpt.text.encode("utf-8", "replace"))
        if size <= left:
            left -= size
            kept.append(excerpt)
    return kept


def file_name(test_name: str) -> str:
    """``test_pay[visa]`` as ``test_pay-visa.html``, a name every system takes."""
    name = re.sub(r"[^\w.-]+", "-", test_name).strip("-.")[:80]
    return f"{name or 'test'}.html"


def _functions(text: str) -> list[tuple[int, int]]:
    """First and last line of every function, decorators included."""
    try:
        tree = ast.parse(text)
    except (SyntaxError, ValueError, RecursionError):
        return []
    return [
        (min([node.lineno, *(d.lineno for d in node.decorator_list)]), node.end_lineno or node.lineno)
        for node in ast.walk(tree) if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef))
    ]


def _span(line: int, functions: list[tuple[int, int]], count: int) -> tuple[int, int]:
    # The outermost: the lines of a helper inside a test say little without the test.
    around = max((f for f in functions if f[0] <= line <= f[1]), key=lambda f: f[1] - f[0], default=None)
    if around is not None and around[1] - around[0] < _MAX_FUNCTION:
        return around
    return max(1, line - _AROUND), min(count, line + _AROUND)


def _merged(spans: list[tuple[int, int]]) -> list[tuple[int, int]]:
    merged: list[tuple[int, int]] = []
    for start, end in sorted(spans):
        if merged and start <= merged[-1][1] + 1:
            merged[-1] = (merged[-1][0], max(merged[-1][1], end))
        else:
            merged.append((start, end))
    return merged
