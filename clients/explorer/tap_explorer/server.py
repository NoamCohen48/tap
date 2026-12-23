"""Loopback browser server with a per-launch login cookie. It reads history and keeps maps; no call
reaches a device."""

from __future__ import annotations

import contextlib
import hashlib
import hmac
import pathlib
from collections.abc import AsyncIterator
from http.cookies import CookieError, SimpleCookie

from connectrpc.code import Code
from connectrpc.errors import ConnectError
from starlette.applications import Starlette
from starlette.middleware import Middleware
from starlette.requests import Request
from starlette.responses import (
    HTMLResponse,
    PlainTextResponse,
    RedirectResponse,
    Response,
    StreamingResponse,
)
from starlette.routing import Mount, Route
from starlette.staticfiles import StaticFiles
from starlette.types import ASGIApp, Receive, Scope, Send

from ._gen.explorer_connect import ExplorerServiceASGIApplication
from .service import SUFFIX, Explorer

STATIC = pathlib.Path(__file__).parent / "static"


def cookie_name(token: str) -> str:
    """Keeps different explorer launches from overwriting one another's cookies."""
    return "tap_explorer_" + hashlib.sha256(token.encode()).hexdigest()[:12]


def create_app(
    token: str, service: Explorer | None = None, static_dir: pathlib.Path = STATIC
) -> Starlette:
    """The Connect service, the pictures and the built page."""
    explorer = service or Explorer()

    @contextlib.asynccontextmanager
    async def lifespan(app: Starlette) -> AsyncIterator[None]:
        try:
            yield
        finally:
            await explorer.close()

    def login(request: Request) -> Response:
        if not hmac.compare_digest(
            request.query_params.get("t", "").encode(), token.encode()
        ):
            return PlainTextResponse("wrong or missing launch token", status_code=401)
        response = RedirectResponse("/", status_code=303)
        response.set_cookie(
            cookie_name(token), token, httponly=True, samesite="strict", path="/"
        )
        return response

    async def picture(request: Request) -> Response:
        evidence_id = request.path_params["id"]
        map_name = request.path_params.get("map")
        try:
            jpeg = await (
                explorer.saved_picture(map_name, evidence_id)
                if map_name
                else explorer.picture(evidence_id)
            )
        except ConnectError as error:
            missing = error.code == Code.NOT_FOUND
            return PlainTextResponse(error.message, status_code=404 if missing else 502)
        # An id names one picture for ever. Private: it can show what the tester saw.
        return Response(
            jpeg,
            media_type="image/jpeg",
            headers={"Cache-Control": "private, max-age=3600, immutable"},
        )

    async def file(request: Request) -> Response:
        name = request.path_params["map"]
        chunks = explorer.export_map(name)
        try:
            # The daemon refuses before its first chunk, while a status can still say so.
            first = await anext(chunks, b"")
        except ConnectError as error:
            missing = error.code == Code.NOT_FOUND
            return PlainTextResponse(error.message, status_code=404 if missing else 502)

        async def whole() -> AsyncIterator[bytes]:
            async with contextlib.aclosing(chunks):
                yield first
                async for chunk in chunks:
                    yield chunk

        return StreamingResponse(
            whole(),
            media_type="application/octet-stream",
            headers={"Content-Disposition": f'attachment; filename="{name}{SUFFIX}"'},
        )

    connect = ExplorerServiceASGIApplication(explorer)
    routes: list[Route | Mount] = [
        Route("/login", login),
        Route("/pictures/{id}", picture),
        Route("/maps/{map}/pictures/{id}", picture),
        Route("/maps/{map}/file", file),
        Mount(connect.path, app=connect),
    ]
    if (static_dir / "index.html").is_file():
        routes.append(Mount("/", Page(directory=static_dir, html=True)))
    else:
        routes.append(
            Route(
                "/",
                lambda request: HTMLResponse(
                    "<h1>Tap Explorer</h1><p>Build clients/explorer/web with bun run build, then restart.</p>",
                    status_code=503,
                ),
            )
        )
    return Starlette(
        routes=routes, middleware=[Middleware(Guard, token=token)], lifespan=lifespan
    )


class Page(StaticFiles):
    """The built page. Its HTML is revalidated on every load, so a rebuilt page (new hashed
    asset names) is picked up; the hashed assets themselves may be cached."""

    def file_response(self, full_path, stat_result, scope, status_code=200) -> Response:
        response = super().file_response(full_path, stat_result, scope, status_code)
        if str(full_path).endswith(".html"):
            response.headers["Cache-Control"] = "no-cache"
        return response


class Guard:
    """Host and same-origin validation precede constant-time cookie authentication."""

    def __init__(self, app: ASGIApp, token: str) -> None:
        self.app = app
        self.token = token.encode()
        self.cookie = cookie_name(token)

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] not in ("http", "websocket"):
            await self.app(scope, receive, send)
            return
        headers = {
            key.decode("latin1").lower(): value.decode("latin1")
            for key, value in scope["headers"]
        }
        host = headers.get("host", "")
        hostname = host if host.endswith("]") else host.rsplit(":", 1)[0]
        problem: tuple[int, str] | None = None
        if hostname not in {"localhost", "127.0.0.1", "[::1]"}:
            problem = (421, "loopback hosts only")
        elif headers.get("origin") not in (None, f"http://{host}"):
            problem = (403, "cross-origin request refused")
        elif scope["path"] != "/login":
            cookies = SimpleCookie()
            try:
                cookies.load(headers.get("cookie", ""))
            except CookieError:
                cookies = SimpleCookie()
            presented = cookies.get(self.cookie)
            if presented is None or not hmac.compare_digest(
                presented.value.encode(), self.token
            ):
                problem = (401, "open the login URL printed by tap-explorer")
        if problem is None:
            await self.app(scope, receive, send)
        elif scope["type"] == "websocket":
            await send({"type": "websocket.close", "code": 1008})
        else:
            await PlainTextResponse(problem[1], status_code=problem[0])(
                scope, receive, send
            )
