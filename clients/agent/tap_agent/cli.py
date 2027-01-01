"""``tap-agent <verb>``: one agent step per invocation; the session lives in the daemon.

The verbs are in ``commands``; this is the process around one of them."""

from __future__ import annotations

import argparse
import json
import os
import sys
from collections.abc import Sequence

from .commands import COMMANDS, build_cli
from .commands.build_cli import observed, run
from .commands.registry import Result
from .commands.setup import skill_text, skill_topics
from .core import EXIT_OK, EXIT_USAGE, Agent, AgentError, AppDiedStep
from .targets import SELECTOR_KEYS, UsageError

__all__ = ["main", "observed", "parser", "run", "skill_text", "skill_topics"]

DESCRIPTION = f"""\
Drive an Android device through a running Tap daemon (`tap start`), one step per call.

  tap-agent devices
  tap-agent attach emulator-5554
  tap-agent app cold-launch com.example.app
  tap-agent app launch com.example.app .ui.ItemActivity --extra item:long=42
  tap-agent snapshot                 # one line per node: @e3  [Button] "Log in"  id=login
  tap-agent tap @e3                  # act on a ref; prints what changed on screen
  tap-agent fill id=email me@example.com
  tap-agent do 'fill id=email me@example.com' 'fill id=password secret' 'tap id=login'   # in one call
  tap-agent tap @e7 --expect toast:saved   # the tap must show a toast containing "saved"
  tap-agent wait text=Welcome
  tap-agent release

A target is a ref from `snapshot` (@e3) or key=value terms joined by commas, all of which must
match: {SELECTOR_KEYS}. Exit codes: 0 ok, 1 the step failed, 2 usage, 3 no answer from the daemon
(an input may still have reached the device), 4 the step ran but a watched app crashed or stopped responding.

`tap-agent skill` prints the guide for an agent.
"""


def parser(kind: type[argparse.ArgumentParser] = argparse.ArgumentParser, only: str | None = None) -> argparse.ArgumentParser:
    root = build_cli.parser(kind, DESCRIPTION, only)
    script = build_cli.verbs(root)["run"]
    script.usage = "%(prog)s [options] (FILE.py | - | -c CODE) [ARGS ...]\n       %(prog)s variables"
    script.epilog = ("Use 'tap-agent run variables' to list the Python bindings. "
                     "When several devices are attached, use devices or select a primary device with --device.")
    return root


def main(argv: Sequence[str] | None = None) -> int:
    words = sys.argv[1:] if argv is None else list(argv)
    args = parser(only=words[0] if words and words[0] in COMMANDS else None).parse_args(words)
    agent = Agent(args.session) if hasattr(args, "session") else None
    try:
        if agent is not None and build_cli.reports_deaths(args):
            print(agent.reporting_deaths(lambda: observed(args, agent), expect=getattr(args, "expect_death", False), fast=build_cli.fast_input(args)))
            code = EXIT_OK
        else:
            code = _print(build_cli.call(args, agent))
        sys.stdout.flush()
        return code
    except KeyboardInterrupt:
        if args.verb == "watch":
            return EXIT_OK  # the way to stop a watch without --for
        raise
    except BrokenPipeError:
        # The reader went away (`history | head`): not an error of ours. Point stdout at nothing so
        # the interpreter's own flush at exit does not fail again.
        os.dup2(os.open(os.devnull, os.O_WRONLY), sys.stdout.fileno())
        return EXIT_OK
    except AppDiedStep as died:
        # The step ran: its output goes where a step's output goes, the exit code says the app died.
        print(died)
        return died.exit_code
    except AgentError as error:
        print(f"error: {error}", file=sys.stderr)
        if error.evidence is not None:
            print(json.dumps({"command_evidence": error.evidence.to_dict()}), file=sys.stderr)
        return error.exit_code
    except UsageError as error:
        print(f"error: {error}", file=sys.stderr)
        return EXIT_USAGE
    finally:
        if agent is not None:
            agent.close()


def _print(output: build_cli.Output) -> int:
    if isinstance(output, Result):
        if output.parts:
            print(output.text)
        if output.note:
            print(output.note, file=sys.stderr)
        return output.exit_code
    if isinstance(output, str):
        print(output)
        return EXIT_OK
    for line in output or ():  # as it comes: somebody may be waiting for it
        print(line, flush=True)
    return EXIT_OK
