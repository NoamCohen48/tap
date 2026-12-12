"""Bootstrap Python code in an isolated interpreter with the runner's Tap handles."""

from __future__ import annotations

import os
import sys
from pathlib import Path
from types import ModuleType

from tap_e2e import Endpoint, Selector, TapClient, TapConnection, all_of, any_of, desc, res, res_id, step, text


def main() -> None:
    source, filename, connection_id, session, hold, attachment_id, step_id, *args = sys.argv[1:]
    sys.argv[:] = [filename, *args]
    sys.path[0] = str(Path(filename).resolve().parent) if filename not in ("-c", "-") else os.getcwd()
    script = ModuleType("__main__")
    if filename not in ("-c", "-"):
        script.__file__ = filename
    sys.modules["__main__"] = script

    endpoint = Endpoint(os.environ["TAP_SERVER"], os.environ.get("TAP_TOKEN"))
    with TapClient(endpoint, step_id=step_id) as client, step(step_id):
        # Resolve the exact connection and any attachment selected by the parent, even if
        # another process releases the session and creates a new one with the same name.
        connection = TapConnection(client, connection_id, name=session, hold=float(hold))
        devices = connection.attached_devices()
        device = next((item for item in devices if item.attached_device_id == attachment_id), None)
        if attachment_id and device is None:
            raise RuntimeError("the selected device was detached before the script started")
        script.__dict__.update(
            client=client, connection=connection, devices=devices, device=device,
            app=device.app if device is not None else None, Selector=Selector, all_of=all_of, any_of=any_of,
            text=text, desc=desc, res=res, res_id=res_id,
        )
        exec(compile(Path(source).read_bytes(), filename, "exec"), script.__dict__)


if __name__ == "__main__":
    main()
