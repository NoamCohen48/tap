"""Who may connect, and how the phone knows this computer.

The computer has a certificate of its own, which no authority signed. Pairing proves it with a short code that
the person reads from the terminal: the phone sends a proof over the code and the certificate it was shown, and
the computer answers with one of its own. Somebody in between has another certificate, so neither proof fits.
The code works once; what the phone keeps is a key and the certificate's hash."""

from __future__ import annotations

import base64
import datetime
import hashlib
import hmac
import pathlib
import secrets
import ssl
import threading

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec

from . import files
from .phones import Phones

ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"  # without the ones that look alike: I L O 0 1
ROUNDS = 600_000
TRIES = 5


def encoded(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).decode().rstrip("=")


def proof(code: str, side: str, certificate: str, nonce: str) -> str:
    """Slow on purpose, so that a code cannot be found from a proof in the time it is good for."""
    plain = "".join(letter for letter in code.upper() if letter in ALPHABET)
    return encoded(hashlib.pbkdf2_hmac("sha256", plain.encode(), f"ask-tap {side} {certificate} {nonce}".encode(), ROUNDS))


class Identity:
    def __init__(self, folder: pathlib.Path):
        folder.mkdir(parents=True, exist_ok=True, mode=0o700)
        self.certificate = folder / "computer.pem"
        if not self.certificate.exists():
            files.write(self.certificate, _certificate())
        self.fingerprint = _fingerprint(self.certificate)
        self._lock = threading.Lock()
        self.phones = Phones(folder)
        self._tries = 0
        self.code = self._new_code()

    @staticmethod
    def _new_code() -> str:
        letters = "".join(secrets.choice(ALPHABET) for _ in range(8))
        return f"{letters[:4]}-{letters[4:]}"

    def pair(self, nonce: str, given: str, name: object = None) -> dict | None:
        """A key for the phone whose proof fits, or None. Either way a code is soon replaced."""
        with self._lock:
            code = self.code
            good = hmac.compare_digest(proof(code, "phone", self.fingerprint, nonce), given)
            self._tries = 0 if good else self._tries + 1
            if good or self._tries >= TRIES:
                self._tries, self.code = 0, self._new_code()
            if not good:
                return None
            phone, key = self.phones.add(name)
            return {"phone": phone, "key": key, "proof": proof(code, "computer", self.fingerprint, nonce)}


def _certificate() -> bytes:
    key = ec.generate_private_key(ec.SECP256R1())
    name = x509.Name([x509.NameAttribute(x509.NameOID.COMMON_NAME, "Ask Tap computer")])
    now = datetime.datetime.now(datetime.timezone.utc)
    certificate = (
        x509.CertificateBuilder().subject_name(name).issuer_name(name).public_key(key.public_key())
        .serial_number(x509.random_serial_number())
        .not_valid_before(now - datetime.timedelta(days=1)).not_valid_after(now + datetime.timedelta(days=3650))
        .sign(key, hashes.SHA256())
    )
    return key.private_bytes(
        serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption(),
    ) + certificate.public_bytes(serialization.Encoding.PEM)


def _fingerprint(path: pathlib.Path) -> str:
    text = path.read_text()
    return encoded(hashlib.sha256(ssl.PEM_cert_to_DER_cert(text[text.index("-----BEGIN CERTIFICATE"):])).digest())
