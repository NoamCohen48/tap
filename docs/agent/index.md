# Tap agent

!!! warning "Experimental"
    `tap-agent`, the server features it is built on (held connections, screen snapshots with
    refs, the event log) and its JSON formats are experimental: they may change in any
    release, including after 1.0, until this notice goes away.

Tap agent (`tap-agent`) lets a coding agent (Claude Code, Cursor, …) drive a device through the same `tap`
server your tests use. The agent reads the screen as text, acts on it, checks the result, and
hands you a log of what it did. That covers checking a change on a real device, reproducing a
bug, or exploring an app before writing a test for it. When the app crashes or stops
responding, the step that noticed says so, with the top of the stack trace
([When the app crashes](session.md#when-the-app-crashes)).

It comes two ways, with the same steps and the same sessions: a **CLI** (one step per call,
for agents that run shell commands) and an **MCP server** (the steps as tools). Both are built
on the Python client. Every command is listed in the
[command reference](commands.md).

## Install

It needs the `tap` server ([The tap server](../guide/server.md)) and Python 3.10+.
The [Download](../download.md) bundle installs it with everything else; on its own, install the
Python client first, then the agent tools, from the GitHub releases:

```bash
pip install https://github.com/NoamCohen48/tap/releases/download/v0.4.0/tap_e2e-0.4.0-py3-none-any.whl
pip install https://github.com/NoamCohen48/tap/releases/download/v0.4.0/tap_agent-0.4.0-py3-none-any.whl
tap start
```

## Connect your agent

=== "Claude Code (MCP)"

    ```bash
    claude mcp add tap -- tap-agent mcp
    ```

=== "Other MCP clients"

    Any client that starts a stdio MCP server, such as Cursor or Claude Desktop:

    ```json
    {
      "mcpServers": {
        "tap": {"command": "tap-agent", "args": ["mcp"]}
      }
    }
    ```

=== "CLI and a skill"

    An agent that runs shell commands can use the CLI directly. A skill, `tap-android`, teaches
    it the flow below. Install it from your project's directory, for Claude Code:

    ```bash
    tap-agent skill install          # .claude/skills/tap-android/SKILL.md
    tap-agent skill install --user   # ~/.claude/skills, for every project
    tap-agent skill install --dir DIR   # the skills folder of another agent
    ```

    Run it again after an upgrade: it replaces the older copy, including any edits of yours.
    `tap-agent skill` alone prints the file, for an agent that takes instructions another way.

    The file holds the everyday loop. It lists topics, such as `performance` or `history`, that the
    agent reads with `tap-agent skill TOPIC` only when a task needs them.

Over MCP the agent is told about the everyday tools only, because each one takes room in its context.
Two more, `more_tools` and `use_tool`, find and run the others. To list every tool, start the server with
`tap-agent mcp --tools all`: for a client that asks you before each tool by name, or one that loads tools as it needs them.

Then ask for something concrete: *"On the emulator, open the Settings app, search for dark
mode and tell me which settings come up."*

## Next

- [A session, step by step](session.md): attach, read the screen, act, check, and what to do
  when a step fails, from a real session.
- [History and kept ranges](export.md): what the agent and its devices did, and how to keep it.
- [Commands](commands.md): every command and MCP tool, with its options.
