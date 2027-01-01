"""Several steps in one call: written by the caller, saved as a routine, or chosen by a model."""

import sys
from typing import Annotated, Literal

from .. import goal as goals
from .. import harness as harnesses
from .. import routines
from .. import steps as step_lines
from ..core import Agent
from ..output import json_text
from .common import Device
from .registry import Arg, Misuse, Result, command

Harness = Literal[tuple(harnesses.HARNESSES)]  # pyright: ignore[reportInvalidTypeForm]
Effort = Literal[harnesses.EFFORTS]  # pyright: ignore[reportInvalidTypeForm]


@command("do", everyday=True, help="Run several steps in one call, stopping at the first surprise; prints a line per step and the screen they led to", deaths=False)
def do(
    agent: Agent, device: Device,
    steps: Annotated[list[str], Arg(
        step_lines.STEP_HELP, min_length=1, max_length=step_lines.MAX_STEPS, metavar="STEP",
        cli_help="A tap-agent command line as one argument, e.g. 'tap text=Apps' 'fill id=search maps' 'key enter': input verbs, wait, settle and scroll-until, "
                 f"with their own options; at most {step_lines.MAX_STEPS}")], *,
    save: Annotated[str | None, Arg("Keep the steps as a routine of this name (a-z, 0-9, -) for `replay`, when every one ran. They run for real.", metavar="NAME")] = None,
    about: Annotated[str, Arg("With {save}: what the routine does, for the list.", metavar="TEXT")] = "",
    values: Annotated[dict[str, str] | None, Arg(
        "With {save}: what {name} in the steps stands for, and its default later. Used in a --sensitive step it is a secret: only its name is kept.",
        cli_help="With --save: what {NAME} in the steps stands for, and its default later (repeatable). Used in a --sensitive step it is a secret: only its name is kept",
        flags=("--value",), metavar="NAME=TEXT", load=routines.parse_values)] = None,
    fast: Annotated[bool, Arg("Send every input without waiting for the screen to be quiet, and look at it only after the last step. "
                              "For steps you know work: an input that changes nothing no longer stops them. Put a `wait` (an ordinary one) where a page changes or something slides in.")] = False,
):
    """Run the next 2 to 5 steps you already know in one call, instead of one call each: a form's
    fields and its button, or a path through menus. Each step is one string, a command line:
    do(steps=['tap "text=Apps"', 'fill id=name "Ada Lovelace"', 'key back']). A later step's target may still be coming
    up. Stops at the first step that fails, changes nothing on screen or meets something
    unexpected, and says which steps ran. Returns the screen it ended on, with refs. For a screen
    you have not seen, aim by text or id, not by ref. End at the point where you must read the
    screen to decide, and before anything that cannot be undone.
    With save, a task you have worked out becomes one `replay` call later: give all of it, from
    'app cold-launch PACKAGE' to a 'wait' for what shows that it worked, with written selectors."""
    if save is not None:
        if fast:
            raise Misuse("{save} needs the screens between the steps, which {fast} leaves out")
        return routines.save(agent, save, steps, about=about, values=values, device=device)
    if about or values:
        raise Misuse("{about} and {values} go with {save}")
    return step_lines.run(agent, steps, device, fast=fast)


@command("replay", everyday=True, help="Run a saved routine again in one call, stopping before anything that is not as it was; without a name, list them", deaths=False)
def replay(
    agent: Agent, device: Device, name: Annotated[str, Arg("The routine; empty lists them all.")] = "", *,
    values: Annotated[dict[str, str] | None, Arg(
        "Other values than the saved ones. A secret may come from TAP_SECRET_NAME in the server's environment instead.",
        cli_help="Another value than the saved one (repeatable); a secret comes from here or from TAP_SECRET_NAME in the environment",
        flags=("--value",), metavar="NAME=TEXT", load=routines.parse_values)] = None,
):
    """Run a routine saved with do(save=...) again in one call: attach lists what there is.
    It starts the app afresh and acts for real each time, so a routine that creates something creates
    another one. It stops before an input whose window, target or switch is not as it was,
    says which steps ran and returns the screen to go on from. A complete run means that its steps
    ran and its last wait held: judge the goal by the screen it returns."""
    return routines.replay(agent, name, values=values, device=device)


@command("goal", only="cli", deaths=False)
def goal(
    agent: Agent, device: Device, goal: Annotated[str, Arg("What to do or find out, in words; name exact values.")], *,
    app: Annotated[str | None, Arg("Cold-launch this app first, so that every run starts from the same screen.", metavar="PACKAGE")] = None,
    saved: Annotated[bool, Arg("Neither use nor keep the steps of an earlier run.")] = True,
    harness: Annotated[Harness, Arg("What runs the model: codex (the installed Codex CLI, ChatGPT sign-in) or claude (the Claude Agent SDK, an API key).")] = harnesses.DEFAULT,
    model: Annotated[str | None, Arg("The harness's model (default " + ", ".join(f"{name}: {entry.model}" for name, entry in harnesses.HARNESSES.items()) + ").")] = None,
    effort: Annotated[Effort, Arg("Its reasoning effort.")] = "low",
    timeout: Annotated[float, Arg("For the whole goal.", unit="seconds")] = 300.0,
    as_json: Annotated[bool, Arg("The outcome as JSON.", flags=("--json",))] = False,
):
    """Experimental. Reach a goal on the device with Codex or Claude: the model picks the steps, a second look checks
    the result, and the way is kept so that the next run needs no model."""
    outcome = goals.run(
        agent, goal, app=app, device=device, saved=saved, harness=harness, model=model, effort=effort, timeout=timeout,
        say=lambda line: print(line, file=sys.stderr, flush=True),
    )
    return Result((json_text(outcome) if as_json else outcome.text(),), exit_code=outcome.exit_code)
