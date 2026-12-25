"""Loopback server of the page, behind a login cookie of its own for each launch."""

from __future__ import annotations

import contextlib
import hashlib
import hmac
import pathlib
from collections.abc import AsyncIterator
from http.cookies import CookieError, SimpleCookie
from urllib.parse import quote

from starlette.applications import Starlette
from starlette.middleware import Middleware
from starlette.requests import Request
from starlette.responses import HTMLResponse, PlainTextResponse, RedirectResponse, Response
from starlette.routing import Mount, Route
from starlette.staticfiles import StaticFiles
from starlette.types import ASGIApp, Receive, Scope, Send

from ._gen.test_ui_connect import TestUiServiceASGIApplication
from .daemon import DaemonError
from .project import Project, Refused, Unknown
from .service import Service

STATIC = pathlib.Path(__file__).parent / "static"
# The page can start programs: nothing of another origin may run in it or frame it.
_POLICY = (
    "default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; "
    "connect-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'"
)


def cookie_name(token: str) -> str:
    """Keeps launches side by side from overwriting one another's cookies."""
    return "tap_test_" + hashlib.sha256(token.encode()).hexdigest()[:12]


def create_app(token: str, project: Project, static_dir: pathlib.Path = STATIC) -> Starlette:
    """The Connect service, the pictures, runs saved as files and the built page."""

    @contextlib.asynccontextmanager
    async def lifespan(app: Starlette) -> AsyncIterator[None]:
        await project.start()
        try:
            yield
        finally:
            await project.close()

    def login(request: Request) -> Response:
        if not hmac.compare_digest(request.query_params.get("t", "").encode(), token.encode()):
            return PlainTextResponse("wrong or missing launch token", status_code=401)
        response = RedirectResponse("/", status_code=303)
        response.set_cookie(cookie_name(token), token, httponly=True, samesite="strict", path="/")
        return response

    async def picture(request: Request) -> Response:
        jpeg = project.store.jpeg(request.path_params["id"])
        if jpeg is None:
            return PlainTextResponse("picture no longer kept", status_code=404)
        # A device's screen: in the page's memory, never in the browser's cache on disk.
        return Response(
            jpeg, media_type="image/jpeg", headers={"Cache-Control": "no-store", "X-Content-Type-Options": "nosniff"}
        )

    async def saved(request: Request) -> Response:
        try:
            name, html = await project.save(request.path_params["id"])
        except (Unknown, Refused, DaemonError) as error:
            return PlainTextResponse(str(error), status_code=404 if isinstance(error, Unknown) else 409)
        # Never opened here: it has a script of its own, and this origin can start programs.
        return Response(html, media_type="text/html", headers={
            "Content-Disposition": f"attachment; filename*=UTF-8''{quote(name)}",
            "Cache-Control": "no-store", "X-Content-Type-Options": "nosniff",
        })

    connect = TestUiServiceASGIApplication(Service(project))
    routes: list[Route | Mount] = [
        Route("/login", login), Route("/pictures/{id}", picture), Route("/files/{id}", saved),
        Mount(connect.path, app=connect),
    ]
    if (static_dir / "index.html").is_file():
        routes.append(Mount("/", _Page(directory=static_dir, html=True)))
    else:
        hint = "<h1>tap-test</h1><p>Build clients/test/web with bun run build, then restart.</p>"
        routes.append(Route("/", lambda request: HTMLResponse(hint, status_code=503)))
    return Starlette(routes=routes, middleware=[Middleware(Guard, token=token)], lifespan=lifespan)


class _Page(StaticFiles):
    """The built page. Its HTML is asked for again on every load, so a rebuilt page is picked up."""

    def file_response(self, full_path, stat_result, scope, status_code=200) -> Response:
        response = super().file_response(full_path, stat_result, scope, status_code)
        if str(full_path).endswith(".html"):
            response.headers["Cache-Control"] = "no-cache"
            response.headers["Content-Security-Policy"] = _POLICY
        return response


class Guard:
    """Loopback host, same origin, then the launch cookie, for everything but the login."""

    def __init__(self, app: ASGIApp, token: str) -> None:
        self.app = app
        self.token = token.encode()
        self.cookie = cookie_name(token)

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] == "lifespan":
            await self.app(scope, receive, send)
            return
        problem = self._problem(scope)
        if problem is None:
            await self.app(scope, receive, send)
        elif scope["type"] == "websocket":
            await send({"type": "websocket.close", "code": 1008})
        else:
            await PlainTextResponse(problem[1], status_code=problem[0])(scope, receive, send)

    def _problem(self, scope: Scope) -> tuple[int, str] | None:
        headers = {key.decode("latin1").lower(): value.decode("latin1") for key, value in scope["headers"]}
        host = headers.get("host", "")
        hostname = host if host.endswith("]") else host.rsplit(":", 1)[0]
        if hostname not in {"localhost", "127.0.0.1", "[::1]"}:
            return 421, "loopback hosts only"
        if headers.get("origin") not in (None, f"http://{host}"):
            return 403, "cross-origin request refused"
        if scope["path"] == "/login":
            return None
        cookies = SimpleCookie()
        with contextlib.suppress(CookieError):
            cookies.load(headers.get("cookie", ""))
        presented = cookies.get(self.cookie)
        if presented is None or not hmac.compare_digest(presented.value.encode(), self.token):
            return 401, "open the login URL printed by tap-test"
        return None
