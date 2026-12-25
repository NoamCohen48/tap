"""Who may use the page, and what it answers."""

from __future__ import annotations

import pytest
from starlette.testclient import TestClient
from tap_e2e.client import Endpoint

from tap_test import __version__
from tap_test.cli import main, parser
from tap_test.daemon import Daemon
from tap_test.project import Project, Unknown
from tap_test.pytest_runner import PytestRunner
from tap_test.server import cookie_name, create_app

RUN = "/tap.test.v1.TestUiService/Run"


@pytest.fixture
def client(tmp_path):
    static = tmp_path / "static"
    static.mkdir()
    (static / "index.html").write_text("<h1>tap-test</h1>")
    # A runner that ends at once and a daemon out of reach: these checks never get that far.
    project = Project(PytestRunner(tmp_path, "/bin/false"), Daemon(Endpoint("127.0.0.1:9", "unused")))
    with TestClient(create_app("secret", project, static), base_url="http://127.0.0.1:9000") as client:
        yield client


def test_the_login_link_opens_the_page_and_nothing_else_does(client):
    assert client.get("/").status_code == 401
    assert client.post(RUN, json={}).status_code == 401
    assert client.get("/login?t=wrong").status_code == 401
    response = client.get("/login?t=secret", follow_redirects=False)
    assert response.status_code == 303
    assert "HttpOnly" in response.headers["set-cookie"] and "SameSite=strict" in response.headers["set-cookie"]
    page = client.get("/")
    assert page.status_code == 200 and page.headers["cache-control"] == "no-cache"
    assert "frame-ancestors 'none'" in page.headers["content-security-policy"]
    assert client.get("/pictures/none").status_code == 404


def test_a_saved_run_is_a_download_and_never_a_page_of_this_origin(client, monkeypatch):
    async def save(self, attempt_id):
        if attempt_id != "one":
            raise Unknown("no such run")
        return "test_é.html", b"<!doctype html>"

    monkeypatch.setattr(Project, "save", save)
    assert client.get("/files/one").status_code == 401
    client.cookies.set(cookie_name("secret"), "secret")
    response = client.get("/files/one")
    assert response.content == b"<!doctype html>" and response.headers["cache-control"] == "no-store"
    assert response.headers["content-disposition"] == "attachment; filename*=UTF-8''test_%C3%A9.html"
    absent = client.get("/files/two")
    assert absent.status_code == 404 and absent.headers["content-type"].startswith("text/plain")


def test_another_site_cannot_start_a_run_even_with_the_cookie(client):
    client.cookies.set(cookie_name("secret"), "secret")
    assert client.post(RUN, json={}, headers={"Host": "evil.example"}).status_code == 421
    assert client.post(RUN, json={}, headers={"Origin": "https://evil.example"}).status_code == 403
    assert client.post(RUN, json={}, headers={"Origin": "http://127.0.0.1:9001"}).status_code == 403


def test_a_test_not_in_the_list_is_refused(client):
    client.cookies.set(cookie_name("secret"), "secret")
    answer = client.post(RUN, json={"testIds": ["-c", "/tmp/evil.ini"]})
    assert answer.json()["code"] in ("not_found", "failed_precondition")
    assert client.post("/tap.test.v1.TestUiService/SetApps", json={"apps": ["x y"]}).json()["code"] == "invalid_argument"


def test_the_command_line(capsys):
    with pytest.raises(SystemExit) as ended:
        main(["--version"])
    assert ended.value.code == 0 and capsys.readouterr().out.strip() == f"tap-test {__version__}"
    args = parser().parse_args(["ui", "tests/e2e", "--app", "com.a.b", "--also-watch", "app.apk"])
    assert args.paths == ["tests/e2e"] and args.app == ["com.a.b"] and str(args.also_watch[0]) == "app.apk"
    with pytest.raises(SystemExit):
        main(["ui", "--app", "not a package"])
    assert "not an app package" in capsys.readouterr().err
