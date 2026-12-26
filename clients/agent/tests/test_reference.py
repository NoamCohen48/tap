"""The generated command reference (scripts/gen_reference.py) covers every verb and MCP tool."""

from __future__ import annotations

import importlib.util
import re
import shlex
from pathlib import Path

from tap_agent import cli, steps
from tap_agent.mcp_server import INSTRUCTIONS

SCRIPT = Path(__file__).resolve().parents[1] / "scripts" / "gen_reference.py"


def _generator():
    spec = importlib.util.spec_from_file_location("gen_reference", SCRIPT)
    assert spec and spec.loader
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def test_reference_covers_every_verb_and_mcp_tool():
    gen = _generator()
    verbs = gen.subparsers(cli.parser())
    tools = gen.mcp_tools()
    assert gen.check(verbs, tools) == []
    page = gen.render(verbs, tools)
    for verb in verbs:
        assert f"### `{verb}`" in page
    for name in tools:
        assert f"`{name}(" in page


def test_skill_examples_are_valid_commands():
    """Every example line parses, and so does every step in a `do`; a command written as `tap-agent X` exists."""
    verbs = set(_generator().subparsers(cli.parser()))
    for page in (None, *cli.skill_topics()):
        text = cli.skill_text(page)
        for block in re.findall(r"```sh\n(.*?)```", text, re.DOTALL):
            for line in block.replace("\\\n", " ").splitlines():
                words = shlex.split(line, comments=True)
                assert words[0] == "tap-agent", line
                args = cli.parser().parse_args(words[1:])
                if args.verb == "do":
                    steps.parse([re.sub(r"\{\w+\}", "x", step) for step in args.steps])
        for command in re.findall(r"`tap-agent ([a-z][a-z-]*)", text):
            assert command in verbs, f"{page}: {command}"


def test_skill_stays_short():
    """An agent pays for the core on every task, and for a topic whenever it reads one."""
    assert len(cli.skill_text().split()) <= 950
    for topic in cli.skill_topics():
        assert len(cli.skill_text(topic).split()) <= 300, topic


def test_skill_names_every_topic():
    """`tap-agent skill TOPIC` is how an agent reaches the reference, so the skill lists them all."""
    table = cli.skill_text().split("| Topic |", 1)[1]
    assert set(re.findall(r"^\| `([a-z]+)` \|", table, re.MULTILINE)) == set(cli.skill_topics())
    for topic in cli.skill_topics():
        assert cli.skill_text(topic).startswith("## ")


def test_skill_install_writes_the_core_where_the_agent_reads_it(tmp_path, monkeypatch, capsys):
    project, home = tmp_path / "project", tmp_path / "home"
    project.mkdir()
    monkeypatch.chdir(project)
    monkeypatch.setattr(Path, "home", lambda: home)
    target = project / ".claude" / "skills" / "tap-android" / "SKILL.md"

    assert cli.main(["skill", "install"]) == 0
    assert capsys.readouterr().out == f"installed: {target}\n"
    assert target.read_text(encoding="utf-8") == cli.skill_text()
    assert cli.main(["skill", "install"]) == 0
    assert capsys.readouterr().out == f"already up to date: {target}\n"
    target.write_text("an older copy", encoding="utf-8")
    assert cli.main(["skill", "install"]) == 0
    assert capsys.readouterr().out == f"updated: {target}\n"
    assert target.read_text(encoding="utf-8") == cli.skill_text()

    assert cli.main(["skill", "install", "--user"]) == 0
    assert (home / ".claude" / "skills" / "tap-android" / "SKILL.md").exists()
    assert cli.main(["skill", "install", "--dir", str(tmp_path / "other")]) == 0
    assert (tmp_path / "other" / "tap-android" / "SKILL.md").exists()


def test_skill_install_refuses_what_it_cannot_do(tmp_path, capsys):
    (tmp_path / "file").write_text("", encoding="utf-8")
    assert cli.main(["skill", "install", "--dir", str(tmp_path / "file")]) == 2
    assert "cannot write" in capsys.readouterr().err
    assert cli.main(["skill", "events", "--user"]) == 2
    assert "go with skill install" in capsys.readouterr().err


def test_mcp_flow_uses_registered_tool_names():
    flow = INSTRUCTIONS.split("Flow:", 1)[1].split("Selectors search", 1)[0]
    calls = set(re.findall(r"\b([a-z_]+)\(", flow))
    assert {"attach", "app", "press_key"} <= calls
    assert calls <= _generator().mcp_tools().keys()


def test_reference_is_written(tmp_path):
    out = tmp_path / "agent.md"
    assert _generator().main(["gen_reference.py", str(out)]) == 0
    assert out.read_text(encoding="utf-8").startswith("# Tap agent command reference\n")
