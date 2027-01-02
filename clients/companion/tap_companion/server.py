"""The requests of Ask Tap, over TLS with this computer's own certificate.

``POST /v1/pair`` is open to everybody; the rest needs the key it gave out. There is one person, so there is
one conversation at a time: a new one ends the last."""

from __future__ import annotations

import http.server
import hmac
import json
import os
import secrets
import socket
import ssl
import threading
import time
from collections.abc import Callable
from typing import Any, cast

from . import CompanionError, __version__, harness
from .catalog import Catalog, unavailable
from .identity import Identity
from .log import log
from .phones import Phone
from .talk import Lost, Talk

LARGEST = 4 << 20
PATIENCE = 25.0
"""How long a request waits for a step. Short enough for networks that drop quiet connections."""
FORGOTTEN = 5 * 60.0
"""A conversation the phone stopped asking about ends after this: the phone itself ends one after three minutes."""


def usable(name: str, plans: bool) -> bool:
    """Whether this computer can run the harness, as far as that shows without starting it."""
    return unavailable(name, plans) is None


class Companion:
    """The conversation and the models it can have, without the network."""

    def __init__(self, identity: Identity, models: list[str], effort: str, plans: bool, paired: Callable[[Phone], None],
                 *, fixed: bool = True, managed: bool = False):
        self.identity, self._effort, self._plans, self.paired = identity, effort, plans, paired
        self.catalog = Catalog(models, fixed, plans, managed)
        self._lock = threading.Lock()
        self._changes = threading.RLock()
        self._talk: tuple[str, Talk] | None = None
        self._talking: tuple[str, str] = ("", "")
        """The ID of the phone that has the conversation, and the model."""
        self.control_key = ""
        """For the other commands of this computer. Empty lets nobody in."""
        self.stop: Callable[[], None] = lambda: None
        self.daemon = False
        self.listens: tuple[str, int] = ("", 0)
        self._began = time.time()
        self._ready: tuple[str, harness.Harness] | None = None
        self._stopped = threading.Event()
        threading.Thread(target=self._tidy, daemon=True).start()
        self._prepare(self.catalog.models[0])

    @property
    def models(self) -> list[str]:
        return self.catalog.models

    def start(self, phone: Phone, model: str, instructions: str, tools: list[dict]) -> str:
        with self._changes:
            if self._stopped.is_set() or not self.identity.phones.contains(phone.id):
                raise Lost()
            if not self.catalog.offers(model):
                raise ValueError(f"this computer does not offer {model}")
            self._replace(None)
            started = self._take(model) or self._open(model)
            number = secrets.token_hex(8)
            try:
                talk = Talk(started, instructions, tools)
            except BaseException:
                started.close()
                raise
            with self._lock:
                self._talking = phone.id, model
                self._talk = number, talk
            log.info("%s started a conversation with %s", phone.name, model)
            self._prepare(model)
            return number

    def _open(self, model: str) -> harness.Harness:
        name, _, chosen = model.partition("/")
        return harness.start(name, chosen, self._effort, self._plans)

    def _prepare(self, model: str) -> None:
        """Starts the program for the next conversation now: Codex takes seconds to start, and a person waits."""
        try:
            ready = (model, self._open(model))
        except CompanionError:
            log.info("%s could not start", model)
            return  # The conversation says so too.
        with self._lock:
            old, self._ready = self._ready, ready
        if old is not None:
            old[1].close()

    def _take(self, model: str) -> harness.Harness | None:
        with self._lock:
            ready, self._ready = self._ready, None
        if ready is None or ready[0] == model:
            return ready and ready[1]
        ready[1].close()
        return None

    def talk(self, number: str, phone: Phone | None = None) -> Talk:
        with self._lock:
            if self._talk is None or self._talk[0] != number or (phone is not None and self._talking[0] != phone.id):
                raise Lost()
            return self._talk[1]

    def end(self, number: str, phone: Phone | None = None) -> None:
        with self._changes:
            self.talk(number, phone)
            self._replace(None)

    def _replace(self, new: tuple[str, Talk] | None) -> None:
        with self._lock:
            old, self._talk = self._talk, new
        if old is not None:
            old[1].close()
            log.info("the conversation ended")

    def status(self) -> dict:
        self.catalog.refresh()
        with self._lock:
            talking = self._talking if self._talk is not None else None
        return {
            "version": __version__, "daemon": self.daemon, "host": self.listens[0], "port": self.listens[1], "pid": os.getpid(), "began": self._began, "models": self.models, "code": self.identity.code,
            "phones": [
                {"id": phone.id, "name": phone.name, "paired": phone.paired, "seen": phone.seen,
                 "talking": talking[1] if talking and talking[0] == phone.id else None}
                for phone in self.identity.phones.all()
            ],
        }

    def remove(self, id: str) -> None:
        """The phone's key stops working now, and so does its conversation."""
        with self._changes:
            phone = self.identity.phones.find(id)
            self.identity.phones.remove(phone.id)
            log.info("%s was removed", phone.name)
            with self._lock:
                talking = self._talk is not None and self._talking[0] == phone.id
            if talking:
                self._replace(None)

    def control(self, what: str, body: dict) -> dict:
        """What the other commands ask for."""
        if what == "remove":
            with self._changes:
                if body["id"]:
                    self.remove(body["id"])
                else:
                    for phone in self.identity.phones.all():
                        self.remove(phone.id)
        elif what == "rename":
            with self._changes:
                self.identity.phones.rename(self.identity.phones.find(body["id"]).id, body["name"])
        elif what == "stop":
            self.stop()
        elif what != "status":
            raise ValueError("this command is not known")
        return self.status()

    def _tidy(self) -> None:
        while not self._stopped.wait(15):
            with self._lock:
                old = self._talk
            if old is not None and time.monotonic() - old[1].seen > FORGOTTEN:
                with self._lock:
                    if self._talk is old:
                        self._talk = None
                old[1].close()
                log.info("the conversation ended, because the phone went away")

    def close(self) -> None:
        with self._changes:
            self._stopped.set()
            self._replace(None)
            with self._lock:
                ready, self._ready = self._ready, None
            if ready is not None:
                ready[1].close()



class _Handler(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    timeout = 60

    def log_message(self, format: str, *args: Any) -> None:
        pass  # A path names a conversation, and nobody reads it.

    def _send(self, status: int, body: dict) -> None:
        data = json.dumps(body).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        if status >= 400:
            self.send_header("Connection", "close")  # The body may not have been read.
            self.close_connection = True
        self.end_headers()
        self.wfile.write(data)

    def _body(self) -> dict:
        length = int(self.headers.get("Content-Length") or 0)
        if not 0 <= length <= LARGEST:
            raise ValueError("the request is too large")
        body = json.loads(self.rfile.read(length) or b"{}")
        if not isinstance(body, dict):
            raise ValueError("a JSON object is needed")
        return body

    def _serve(self) -> None:
        companion = cast(Server, self.server).companion
        path = self.path.split("/")[1:]
        try:
            if (self.command, path) == ("POST", ["v1", "pair"]):
                return self._pair(companion)
            key = (self.headers.get("Authorization") or "").removeprefix("Bearer ")
            if self.command == "POST" and len(path) == 3 and path[:2] == ["v1", "computer"]:
                if not companion.control_key or not hmac.compare_digest(key.encode(), companion.control_key.encode()):
                    return self._send(401, {"error": "only for this computer"})
                return self._send(200, companion.control(path[2], self._body()))
            phone = companion.identity.phones.of(key)
            if phone is None:
                return self._send(401, {"error": "pair this phone first"})
            if (self.command, path) == ("GET", ["v1", "models"]):
                return self._send(200, companion.catalog.payload())
            if (self.command, path) == ("DELETE", ["v1", "phone"]):
                companion.remove(phone.id)
                return self._send(200, {})
            if (self.command, path) == ("POST", ["v1", "conversations"]):
                body = self._body()
                return self._send(200, {"id": companion.start(phone, body["model"], body["instructions"], body["tools"])})
            if len(path) == 3 and path[:2] == ["v1", "conversations"]:
                if self.command == "DELETE":
                    companion.end(path[2], phone)
                    return self._send(200, {})
                if self.command == "POST":
                    body = self._body()
                    return self._send(200, companion.talk(path[2], phone).next(
                        body.get("said") or [], body.get("result"), PATIENCE, body.get("first")))
            self._send(404, {"error": "there is nothing here"})
        except Lost:
            self._send(410, {"error": "the conversation is over"})
        except CompanionError as error:
            self._send(503, {"error": str(error)})
        except (KeyError, TypeError, ValueError) as error:
            self._send(400, {"error": str(error)})

    do_GET = do_POST = do_DELETE = _serve

    def _pair(self, companion: Companion) -> None:
        body = self._body()
        answer = companion.identity.pair(str(body["nonce"]), str(body["proof"]), body.get("name"))
        if answer is None:
            log.info("a phone at %s gave a wrong code", self.client_address[0])
            return self._send(403, {"error": "the code does not fit"})
        phone = answer.pop("phone")
        log.info("%s was paired from %s", phone.name, self.client_address[0])
        self._send(200, answer)
        companion.paired(phone)


class Server(http.server.ThreadingHTTPServer):
    daemon_threads = True

    def __init__(self, companion: Companion, host: str, port: int):
        self.companion = companion
        self._tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        self._tls.minimum_version = ssl.TLSVersion.TLSv1_2
        self._tls.load_cert_chain(companion.identity.certificate)
        super().__init__((host, port), _Handler)
        companion.listens = host, self.server_address[1]

    def get_request(self) -> tuple[Any, Any]:
        connection, address = super().get_request()
        # The handshake happens in the request's own thread, so a silent client holds up nobody.
        return self._tls.wrap_socket(connection, server_side=True, do_handshake_on_connect=False), address

    def handle_error(self, request: Any, client_address: Any) -> None:
        pass  # A phone that hung up, or something that does not speak TLS.


def address() -> str:
    """This computer's address in its network. Nothing is sent: a UDP socket only picks the way out."""
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as probe:
        try:
            probe.connect(("192.0.2.1", 9))
            return probe.getsockname()[0]
        except OSError:
            return "127.0.0.1"
