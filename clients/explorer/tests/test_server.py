"""Loopback, launch-token and same-origin protection, and what the page can ask for."""

from __future__ import annotations

import pytest
from starlette.testclient import TestClient
from tap_e2e.client import Endpoint

from tap_explorer.server import cookie_name, create_app
from tap_explorer.service import Explorer

SERVICE = "/tap.explorer.v1.ExplorerService"
OFFLINE = Endpoint("127.0.0.1:9", "unused")


@pytest.fixture
def page(tmp_path):
    """A signed-in browser on an explorer of the given server."""
    (tmp_path / "index.html").write_text("<h1>Explorer</h1>")
    opened: list[TestClient] = []

    def open_page(explorer: Explorer) -> TestClient:
        client = TestClient(
            create_app("secret", explorer, tmp_path), base_url="http://127.0.0.1:9000"
        )
        client.__enter__()
        opened.append(client)
        assert client.get("/login?t=secret").status_code == 200
        return client

    yield open_page
    for client in opened:
        client.__exit__(None, None, None)


def test_login_requires_the_token_and_sets_a_strict_cookie(tmp_path):
    (tmp_path / "index.html").write_text("<h1>Explorer</h1>")
    app = create_app("secret", Explorer(endpoint=OFFLINE), tmp_path)
    with TestClient(app, base_url="http://127.0.0.1:9000") as client:
        for path in ("/", "/pictures/e1", "/maps/shop/file", "/login?t=wrong"):
            assert client.get(path).status_code == 401
        assert client.post(f"{SERVICE}/ListSessions", json={}).status_code == 401
        response = client.get("/login?t=secret", follow_redirects=False)
        assert response.status_code == 303
        assert "HttpOnly" in response.headers["set-cookie"]
        assert "SameSite=strict" in response.headers["set-cookie"]
        assert client.get("/").headers["cache-control"] == "no-cache"


def test_other_hosts_and_origins_are_refused_even_with_the_cookie(page):
    client = page(Explorer(endpoint=OFFLINE))
    assert client.cookies.get(cookie_name("secret"))
    assert client.get("/", headers={"Host": "evil.example"}).status_code == 421
    for origin in ("https://evil.example", "http://localhost:9001"):
        assert (
            client.post(
                f"{SERVICE}/ListSessions", json={}, headers={"Origin": origin}
            ).status_code
            == 403
        )


def test_the_page_cannot_reach_a_device(page):
    client = page(Explorer(endpoint=OFFLINE))
    for method in ("Execute", "Attach", "CaptureEvidence"):
        assert client.post(f"{SERVICE}/{method}", json={}).status_code == 404


def test_a_map_and_its_pictures_come_from_the_server(page, tap):
    fake, endpoint = tap
    client = page(Explorer("c1", "com.example.shop", endpoint))
    listed = client.post(f"{SERVICE}/ListSessions", json={}).json()
    assert listed["openConnectionId"] == "c1"
    assert listed["openPackageName"] == "com.example.shop"
    drawn = client.post(
        f"{SERVICE}/GetMap",
        json={"selection": {"connectionIds": ["c1"]}, "packageName": "a.b"},
    )
    assert drawn.json()["map"]["packageName"] == "com.example.shop"
    assert fake.requests[-1].package_name == "a.b"

    picture = client.get("/pictures/e1")
    assert picture.content == b"jpeg"
    assert picture.headers["content-type"] == "image/jpeg"
    assert picture.headers["cache-control"].startswith("private")
    assert client.get("/pictures/secure").status_code == 404
    assert client.get("/pictures/gone").status_code == 404


def test_a_session_is_saved_corrected_and_deleted_as_a_map(page, tap):
    fake, endpoint = tap
    client = page(Explorer(endpoint=endpoint, map_name="shop"))

    def ask(method: str, body: dict):
        return client.post(f"{SERVICE}/{method}", json=body)

    assert ask("ListSessions", {}).json()["openMapName"] == "shop"
    selection = {"connectionIds": ["c1"]}
    added = ask("AddToMap", {"mapName": "shop", "selection": selection}).json()
    assert added["addedVisits"] == 30 and added["map"]["name"] == "shop"
    assert ask("ListMaps", {}).json()["maps"] == [{"name": "shop"}]
    assert ask("GetMap", {"mapName": "shop"}).status_code == 200
    sides = {"before": {"mapName": "shop"}, "after": {"selection": selection}}
    assert ask("CompareMaps", sides).status_code == 200
    assert fake.requests[-1].before.map_name == "shop"
    rename = {"screenId": "s1", "name": "Basket"}
    assert ask("EditMap", {"mapName": "shop", "rename": rename}).status_code == 200
    assert fake.requests[-1].rename.name == "Basket"

    assert client.get("/maps/shop/pictures/e1").content == b"saved jpeg"
    exported = client.get("/maps/shop/file")
    assert exported.content == b"one map"
    assert 'filename="shop.tapmap"' in exported.headers["content-disposition"]

    assert ask("DeleteMap", {"mapName": "shop"}).status_code == 200
    assert ask("DeleteMap", {"mapName": "shop"}).json()["code"] == "not_found"
    for path in ("/maps/shop/pictures/e1", "/maps/shop/file"):
        assert client.get(path).status_code == 404


def test_the_page_switches_learning(page, tap):
    fake, endpoint = tap
    client = page(Explorer(endpoint=endpoint))
    on = {"packageName": "com.example.shop", "on": True, "pictures": True}
    app = client.post(f"{SERVICE}/SetLearning", json=on).json()["app"]
    assert app["mapName"] == "com.example.shop" and fake.requests[-1].pictures
    listed = client.post(f"{SERVICE}/ListLearning", json={}).json()
    assert listed["apps"] == [app]


def test_a_refusal_keeps_the_servers_words(page, tap):
    _, endpoint = tap
    refused = page(Explorer(endpoint=endpoint)).post(f"{SERVICE}/GetMap", json={})
    assert refused.json() == {
        "code": "invalid_argument",
        "message": "select a connection",
    }


def test_no_server_is_unavailable_not_a_crash(page):
    client = page(Explorer(endpoint=OFFLINE))
    failed = client.post(f"{SERVICE}/ListSessions", json={})
    assert failed.json()["code"] == "unavailable"
    assert client.get("/pictures/e1").status_code == 502
