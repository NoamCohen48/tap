"""Python against a device, the MCP server and the skill an agent is given."""

import sys
from importlib import resources
from pathlib import Path
from typing import Annotated, Literal

from ..core import Agent
from ..script import DEFAULT_RUN_TIMEOUT, RUN_VARIABLES, run_python
from ..targets import UsageError
from .registry import DESTROYS, Arg, Misuse, Result, command

RunDevice = Annotated[str | None, Arg("Serial to attach or select as the primary device.", flags=("-d", "--device"))]
RunTime = Annotated[float, Arg("Time limit for Python.", flags=("--for",), unit="seconds", gt=0)]
RunSettle = Annotated[bool, Arg("Include what changed on screen after the script.")]
Keep = Annotated[bool, Arg("Keep the device attached to the named session.")]


@command("run", help="Run a Python file, inline code, or stdin against a device", tool="run_python", effect=DESTROYS, deaths=False, opt_in=True)
def run(
    agent: Agent, device: RunDevice, *,
    code: Annotated[str | None, Arg("Inline Python. Supply exactly one of code or path.", blank=True)] = None,
    path: Annotated[str | None, Arg("Path to a .py file on the MCP host.")] = None,
    args: Annotated[list[str], Arg("Arguments passed to the script.")] = [],  # noqa: B006
    duration: RunTime = DEFAULT_RUN_TIMEOUT, settle: RunSettle = False, keep: Keep = False,
):
    """Execute Python on the MCP host with Tap handles for the session's devices. Requires --allow-run."""
    result = run_python(agent, code=code, path=path, args=args, device=device, timeout=duration, settle=settle, keep=keep, capture_output=True)
    output = {"stdout": result.stdout, "stderr": result.stderr}
    return Result((result.summary, *(f"{name}\n{text}" for name, text in output.items() if text)),
                  data={"exit_code": result.exit_code, **output, "summary": result.summary}, exit_code=result.exit_code)


@run.cli
def run_script(
    agent: Agent, device: RunDevice, *,
    code: Annotated[str | None, Arg("Inline Python.", flags=("-c",), metavar="CODE")] = None,
    duration: RunTime = DEFAULT_RUN_TIMEOUT, settle: RunSettle = False, keep: Keep = False,
    script_args: Annotated[list[str], Arg("Python file or - for stdin, followed by script arguments. With -c, use -- before flag-like arguments. "
                                          "Use variables to list bindings.", metavar="SCRIPT [ARGS ...]", rest=True)] = [],  # noqa: B006
):
    """The script has the terminal: its output is not collected, and what it exits with is the exit code."""
    path, parts = None, script_args[1:] if script_args[:1] == ["--"] else script_args
    if code is None:
        if not parts:
            raise UsageError("run needs a Python file, -c CODE, or - for stdin")
        path, *parts = parts
        if path == "variables":
            if parts:
                raise UsageError("run variables takes no script arguments")
            return RUN_VARIABLES.removesuffix("\n")
    stdin = path == "-"
    result = run_python(agent, code=sys.stdin.buffer.read() if stdin else code, path=None if stdin else path, args=parts, device=device,
                        timeout=duration, settle=settle, keep=keep, stdin_source=stdin)
    return Result(note=result.summary, exit_code=result.exit_code)


@command("mcp", help="Run the MCP server on stdio (same sessions as the CLI)", only="cli", deaths=False)
def mcp(
    *, allow_run: Annotated[bool, Arg("Enable run_python, which executes Python on this host.")] = False,
    tools: Annotated[Literal["everyday", "all"], Arg("everyday: what most tasks need, and two tools that find and run the others; "
                                                     "all: every tool, about 30,000 tokens of the model's context.")] = "everyday",
):
    from ..mcp_server import serve

    serve(allow_run=allow_run, every_tool=tools == "all")


def skill_topics() -> list[str]:
    folder = resources.files("tap_agent").joinpath("skill")
    return sorted(entry.name.removesuffix(".md") for entry in folder.iterdir() if entry.name.endswith(".md"))


def skill_text(topic: str | None = None) -> str:
    """The skill an agent is given, or one of the reference topics it asks for."""
    root = resources.files("tap_agent")
    page = root.joinpath("skill", f"{topic}.md") if topic else root.joinpath("SKILL.md")
    return page.read_text(encoding="utf-8")


def install_skill(folder: Path) -> str:
    """Write the skill into an agent's skills folder, replacing an older copy, and say what was done.

    Only the core is written: the topics are read from the installed CLI, so they never go stale.
    """
    target = folder / "tap-android" / "SKILL.md"
    text = skill_text()
    try:
        old = target.read_text(encoding="utf-8") if target.exists() else None
        if old == text:
            return f"already up to date: {target}"
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(text, encoding="utf-8")
    except (OSError, UnicodeError) as error:
        raise UsageError(f"cannot write {target}: {error}") from error
    return f"{'installed' if old is None else 'updated'}: {target}"


@command("skill", help="Print the agent skill (SKILL.md) or one of its reference topics, or install the skill", only="cli", deaths=False)
def skill(
    topic: Annotated[Literal[(*skill_topics(), "install")] | None,  # pyright: ignore[reportInvalidTypeForm]
                     Arg("A reference topic of the skill; install: write SKILL.md where an agent reads skills (default: .claude/skills in the current directory).")] = None, *,
    user: Annotated[bool, Arg("install: into ~/.claude/skills, for every project.", one_of="where")] = False,
    skills_dir: Annotated[str | None, Arg("install: into this skills folder, for other agents.", flags=("--dir",), metavar="DIR", one_of="where")] = None,
):
    if topic != "install":
        if user or skills_dir is not None:
            raise Misuse("{user} and {skills_dir} go with skill install")
        return skill_text(topic).removesuffix("\n")
    if skills_dir is not None:
        folder = Path(skills_dir).expanduser()
    else:
        folder = (Path.home() if user else Path.cwd()) / ".claude" / "skills"
    return install_skill(folder)
