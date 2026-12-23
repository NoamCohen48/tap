"""The file in which an app's owner says what the crawler may do, and gives it values.

```toml
never = ["Import backup", "btn_sync"]   # part of a name or of an id
allow = ["Submit"]                      # a whole name or a whole id
permissions = "allow"                   # or "deny"; "allow" without this line

[fields]                                # part of a field's id, hint or name
email = "test@example.com"
password = { env = "SHOP_PASSWORD" }
```
"""

from __future__ import annotations

import os
import pathlib
import sys
from collections.abc import Mapping
from dataclasses import dataclass, field
from typing import Any

if sys.version_info >= (3, 11):
    import tomllib
else:
    import tomli as tomllib


@dataclass(frozen=True)
class Rules:
    """What the owner allows, forbids and fills in."""

    never: tuple[str, ...] = ()
    allow: tuple[str, ...] = ()
    allow_permissions: bool = True
    fields: Mapping[str, str] = field(default_factory=dict)

    def forbids(self, *names: str) -> str | None:
        """The entry of ``never`` that is part of one of the names."""
        return next(
            (
                entry
                for entry in self.never
                if any(entry.casefold() in name.casefold() for name in names)
            ),
            None,
        )

    def allows(self, *names: str) -> bool:
        whole = {name.strip().casefold() for name in names if name.strip()}
        return any(entry.strip().casefold() in whole for entry in self.allow)

    def value(self, *names: str) -> str | None:
        """The owner's value for a field with one of these names."""
        return next(
            (
                value
                for key, value in self.fields.items()
                if any(key.casefold() in name.casefold() for name in names)
            ),
            None,
        )


def load(file: pathlib.Path, env: Mapping[str, str] = os.environ) -> Rules:
    """Reads the file; raises ValueError with what is wrong in it."""
    try:
        data = tomllib.loads(file.read_text("utf-8"))
    except (tomllib.TOMLDecodeError, UnicodeDecodeError) as error:
        raise ValueError(f"{file}: {error}") from error
    unknown = data.keys() - {"never", "allow", "permissions", "fields"}
    if unknown:
        raise ValueError(f"{file}: unknown: {', '.join(sorted(unknown))}")
    permissions = data.get("permissions", "allow")
    if permissions not in ("deny", "allow"):
        raise ValueError(f'{file}: permissions is "deny" or "allow"')
    fields = data.get("fields", {})
    if not isinstance(fields, dict):
        raise ValueError(f"{file}: fields is a table of names and values")
    return Rules(
        never=_texts(file, data, "never"),
        allow=_texts(file, data, "allow"),
        allow_permissions=permissions == "allow",
        fields={key: _value(file, key, value, env) for key, value in fields.items()},
    )


def _texts(file: pathlib.Path, data: dict[str, Any], key: str) -> tuple[str, ...]:
    texts = data.get(key, [])
    if not isinstance(texts, list) or not all(
        isinstance(text, str) and text.strip() for text in texts
    ):
        raise ValueError(f"{file}: {key} is a list of names")
    return tuple(texts)


def _value(file: pathlib.Path, key: str, value: Any, env: Mapping[str, str]) -> str:
    if isinstance(value, str):
        return value
    if isinstance(value, dict) and list(value) == ["env"]:
        found = env.get(str(value["env"]))
        if found is None:
            raise ValueError(f"{file}: {key}: {value['env']} is not set")
        return found
    raise ValueError(f'{file}: {key} is a text or {{ env = "NAME" }}')
