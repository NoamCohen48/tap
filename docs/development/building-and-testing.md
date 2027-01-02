# Building and testing

## Setup

You need:

- the Android SDK with API 36 and build tools 36.0.0;
- a JDK 17. Gradle finds one in `~/.gradle/jdks`, an OS install or setup-java in CI, whatever
  `JAVA_HOME` points at;
- Python 3.10+ for the Python client, `tap-agent`, `tap-studio`, `tap-watcher`, `tap-explorer` and `tap-test`;
- [Bun](https://bun.sh) 1.3 for the `tap-studio`, `tap-watcher`, `tap-explorer` and `tap-test` pages and the page of a saved test;
- optionally, GraalVM 21 (`GRAALVM_HOME`) for the native `tap` binary;
- for device tests, one or more devices or emulators with API 26+ visible to `adb`.

Dependency and plugin versions live in `gradle/libs.versions.toml`, and the shared JVM module
setup in the `build-logic/` convention plugins.

```bash
git clone https://github.com/NoamCohen48/tap.git && cd tap
python -m venv .venv
.venv/bin/pip install -e "clients/python[dev]" -e clients/agent -e "clients/studio[dev]" \
  -e "clients/watcher[dev]" -e "clients/explorer[dev]" -e "clients/test[dev]" \
  -e "clients/companion[dev]"
(cd clients/studio/web && bun install && bun run build)    # the tap-studio page
(cd clients/watcher/web && bun install && bun run build)   # the tap-watcher page
(cd clients/explorer/web && bun install && bun run build)  # the tap-explorer page
(cd clients/test/web && bun install && bun run build)      # the tap-test page
(cd web/run && bun install && bun run build)               # the page of a saved test, for the server
```

## Building

```bash
./gradlew :host:daemon:installDist     # JVM server: host/daemon/build/install/tap/bin/tap
./gradlew :host:daemon:nativeCompile   # native server: host/daemon/build/native/nativeCompile/tap
./gradlew :device:driver:assembleDebug :device:driver:assembleAndroidTest :fixture-app:assembleDebug
```

The server bundles the driver APKs, so a server you build yourself installs the matching
driver on each device the first time a session opens. It also bundles the page of a saved test, which Bun
builds: run `bun run build` in `web/run` before Gradle. Without it the server works, but cannot save a test as a file.

## Unit tests

No device needed. Run them before every pull request:

```bash
./gradlew :contracts:protocol:test :host:core:test :host:daemon:test \
  :device:driver:command-engine:test :device:driver:screen:test :device:driver:screen:lint \
  :device:driver:core:test :device:driver:core:lint \
  :clients:kotlin:sdk:test :clients:kotlin:junit5:test
.venv/bin/pytest -n auto clients/python/tests/unit clients/agent/tests
.venv/bin/pytest clients/studio/tests
.venv/bin/pytest clients/watcher/tests
.venv/bin/pytest clients/explorer/tests
.venv/bin/pytest clients/test/tests
.venv/bin/pytest clients/companion/tests
(cd clients/studio/web && bun run test)
(cd clients/watcher/web && bun run test)
(cd clients/explorer/web && bun run test)
(cd clients/test/web && bun run test)
(cd web/run && bun run test)
```

Run Studio, watcher, explorer, test and companion in separate pytest invocations: their test packages share the name
`tests` and conflict when collected together in the default import mode.

## Client suites

Both suites run against real devices. They start a server, run the fixture tests on every
serial you pass (two-device tests are skipped with one serial), and stop the server again:

```bash
./gradlew :samples:fixture-tests:test -Ptap.serials=emulator-5554

TAP_BIN=$PWD/host/daemon/build/native/nativeCompile/tap TAP_MANAGE_DAEMON=1 \
  TAP_SERIALS=emulator-5554 .venv/bin/pytest clients/python/tests
```

## Device validation

`:host:validation:deviceTest` is the fault-injection suite, one class per scenario: recovery,
fencing, transport faults, cancellation, heartbeats, selectors, input, scrolling, permissions
and multi-device isolation. Without `-Ptap.serials` every test is skipped.

```bash
./gradlew :host:validation:deviceTest -Ptap.serials=emulator-5554
```

It uses the validation build of the driver (which adds fault injection) and the fixture app by
default; override them with `-Ptap.driverApk=`, `-Ptap.driverTestApk=` and `-Ptap.fixtureApk=`.
Journals and device locks live in `~/.tap/sessions` (or `$TAP_STATE_DIR/sessions`).

!!! danger "Reboots"

    `-Ptap.reboot=true` adds `LateMutationQuarantineTest`, which **reboots every device you
    pass**. Never use it on shared devices or for routine development. Without it, nothing is
    rebooted.

## Product probe

`tap-product-probe` measures query latency and lists the accessibility inventory of screens in
any installed app, without adding app-specific code to Tap. Each final argument is
`tap text|ready text|screen name`, with `-` for the first screen:

```bash
./gradlew :host:validation:installDist
host/validation/build/install/tap-product-probe/bin/tap-product-probe emulator-5554 \
  device/driver/build/outputs/apk/product/debug/driver-product-debug.apk \
  device/driver/build/outputs/apk/androidTest/product/debug/driver-product-debug-androidTest.apk \
  /path/to/app.apk com.example.app .MainActivity '-|Home|home' 'Settings|Appearance|settings'
```

## Changing the protocol

`contracts/proto/**/*.proto` is the only schema. After editing it:

1. run `./gradlew :contracts:protocol:test :host:daemon:test` (the wire golden bytes and the
   server tests);
2. regenerate the committed code. The page generators need `bun install` in the client's `web` folder:

    ```bash
    .venv/bin/python clients/python/scripts/gen_stubs.py   # needs the grpcio-tools it pins
    .venv/bin/python scripts/gen_event_redaction.py
    for client in studio watcher explorer test; do
      .venv/bin/python clients/$client/scripts/gen_protos.py
    done
    ```

3. update the guide and reference pages that describe the change, `.docs/server-api.md`, and
   `.docs/protocol-contract.md` for the device protocol.

After editing a client's own `proto` folder, run that client's `gen_protos.py`. The one of `tap-test` also
writes `web/run/src/gen`; after a change in `web/run`, run its tests and build, then those of `clients/test/web`.

While Tap is 0.x, a breaking change is fine. Delete what is no longer needed, without `reserved` or fields that do
nothing, and set `contracts/proto/BREAKING_BASELINE` to the last commit on `main` before the break: CI runs
`buf breaking` against it. CI also fails when generated code is out of date.

## Native image

`GRAALVM_HOME=/path/to/graalvm-21 ./gradlew :host:daemon:nativeCompile` builds the native
server. If a new dependency uses reflection, re-record the configuration in
`host/daemon/src/main/resources/META-INF/native-image` by running the JVM server with the
GraalVM tracing agent
(`JAVA_OPTS=-agentlib:native-image-agent=config-output-dir=...`) through a smoke flow.

## Documentation

`docs/` is this site (MkDocs Material). `scripts/build-docs.sh` generates the Kotlin (Dokka),
Python and gRPC references, builds the site into `build/site`, and a Markdown edition into
`build/docs-md`. It needs JDK 17, `buf`, `protoc-gen-doc` and
`pip install -r docs/requirements.txt -e "clients/python[dev]"`. `mkdocs serve` previews the
guide alone.

## Continuous integration and releases

CI (`.github/workflows/ci.yml`) uses the same validation jobs on PRs and main: proto checks,
JVM and Python unit tests, native compilation and CLI/RPC smokes, the `tap-studio`,
`tap-watcher`, `tap-explorer` and `tap-test` pages and back ends, and device tests on an API 34
emulator. A workflow regression test guards this coverage parity.

The device tests depend on the version, not on the branch. While `tap.version` has no tag (the PR
that bumps it, then `main` until the release is tagged), CI runs both client suites in full, on two
emulators side by side. Otherwise it runs a smoke lane: the core tests of each suite. Both include
the `tap-agent` and `tap-studio` smokes. To run everything on a branch, for example after changing
the driver, start CI by hand:

```bash
gh workflow run CI --ref my-branch
```

Runner timing and cache hits may still differ: concurrent tests must synchronize explicitly,
including before advancing a fake clock. Publishing and Pages deployment remain separately
gated; PRs never publish a release. Every component shares
`tap.version` in `gradle.properties`; the Python packages mirror it in their `pyproject.toml`
files so source packages remain self-contained. CI rejects version drift and tests the release
packaging and publication guards. After successful CI on `main`, the Release workflow creates
`v<version>` once and publishes all components and platform bundles on one GitHub Release.
Existing public versions are never replaced. Manual dispatch with the same tag can resume an
interrupted release. See
[Releases and versions](../reference/releases.md).
