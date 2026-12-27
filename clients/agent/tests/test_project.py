"""Which session an agent gets when it names none."""
# pyright: reportMissingImports=false

from __future__ import annotations

import re

import pytest

from tap_agent import Agent, AgentError, project, routines


@pytest.fixture
def checkout(tmp_path, monkeypatch):
    monkeypatch.delenv("TAP_AGENT_SESSION", raising=False)

    def make(path: str):
        place = tmp_path / path
        (place / ".git").mkdir(parents=True)
        (place / "app" / "src").mkdir(parents=True)
        monkeypatch.chdir(place)
        return place

    return make


def test_a_project_has_one_session_of_its_own(checkout, monkeypatch):
    place = checkout("work/My Shop!")
    name = Agent().session
    assert re.fullmatch(r"agent-My-Shop-[0-9a-f]{6}", name)
    monkeypatch.chdir(place / "app" / "src")
    assert Agent().session == name and routines.folder() == place / "tap-routines"
    # Another checkout of the same name, and a worktree inside this one, are other projects.
    others = [checkout("other/My Shop!"), checkout("work/My Shop!/trees/fix")]
    names = {name}
    for other in others:
        monkeypatch.chdir(other)
        names.add(Agent().session)
    assert len(names) == 3


def test_a_name_that_is_given_wins(checkout, monkeypatch):
    checkout("shop")
    monkeypatch.setenv("TAP_AGENT_SESSION", "ci")
    assert Agent().session == "ci" and Agent("mine").session == "mine"


def test_a_folder_without_a_usable_name_still_has_a_session(checkout):
    checkout("\u05d7\u05e0\u05d5\u05ea")
    assert re.fullmatch(r"agent-[0-9a-f]{6}", project.session_name())


def test_agents_of_two_projects_do_not_share_a_device(fake, client, checkout):
    checkout("one")
    first = Agent(client=client)
    first.attach("emulator-5554")
    checkout("two")
    second = Agent(client=client)
    with pytest.raises(AgentError) as error:
        second.key("back")
    assert f"other sessions, which may be another agent's: '{first.session}'" in str(error.value)
    assert "already" not in second.attach("85e49002")
    assert fake.connections.connects == 2
    second.release()
    assert "the session already had emulator-5554, last used 2s ago" in first.attach("85e49002")
