# tap-test (experimental)

A page in the browser that lists a project's tests, runs them, runs them again on change, and shows
each step with its screens, code, elements and device log. The tests are pytest's, or those of any
runner that `tap-test.toml` names. Usage: `docs/test/`.

```sh
# From the repository root; clients never start the daemon.
uv venv .venv
uv pip install --python .venv/bin/python -e clients/python -e 'clients/test[dev]'
(cd clients/test/web && bun install && bun run build)
cd my-project && tap-test ui --app com.example.shop
```

The server binds loopback, guards Host/Origin and uses a per-launch HttpOnly cookie. The page names
tests, never commands: what is run is fixed when `tap-test` starts. The daemon token stays in the back end,
which only reads from the daemon; the test runner it starts connects by itself.

- `tap_test/runner.py`, `events.py`: a test runner as a process, and what it tells. `pytest_runner.py` with
  `_plugin/tap_test_reporter.py` is pytest; `config.py` is the command `tap-test.toml` names.
- `project.py`: the list, the run, file watching. `attempts.py`: the steps of a test and their screens.
- `service.py`, `server.py`, `daemon.py`: the page's RPCs, access, the daemon channel.
- `web/`: the page. It shares colours and the words for a call with the watcher (`web/parts`), and the view of a
  run with the file that **Save as file** downloads (`web/run`; the daemon makes the file).

Tests need no device: `tests/fakes.py` is a daemon with a toy app, and the real pytest plugin runs against it.

```sh
.venv/bin/pytest clients/test/tests
(cd clients/test/web && bun run test)
.venv/bin/python clients/test/scripts/gen_protos.py --check
```
