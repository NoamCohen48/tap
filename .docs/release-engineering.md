# Versioning, CI and releases

## Decision: one Tap version

Approved by the owner on 2026-11-07: replace independent component versions and release sets
with **one version, initially 0.1.0**, for the daemon, bundled driver, contracts, Kotlin SDK,
JUnit extension, Python SDK, Tap agent, Tap Studio, Tap watcher, Tap explorer, Tap test and experimental sync SDK.
This deliberately supersedes this record's earlier per-family design. The original plan is
not the release source of truth.

Why: these components are developed together, share the same protocol and should be one
installable product. Independent tags forced dependency-order orchestration and allowed the
website to advertise a bundle that nobody had published. The 0.1.0 version-preparation commit
changed numbers and links but created no tags or release runs, so the first unified release
used that number without replacing anything. 0.1.0 shipped on 2026-11-08 (record below).

Earlier `daemon/v*`, `client-*/v*` and `sync-sdk/v*` tags/releases remain immutable history.
New releases use only `vX.Y.Z`. The Release set and Bundle workflows are removed; only
`release.yml` creates releases, so nothing can combine different component versions.

## Version sources

- `gradle.properties`: **`tap.version=0.5.0`**, the canonical release version.
- Root `build.gradle.kts`: every project uses that value and group
  `io.github.noamcohen48.tap`, including `device/sync-sdk` (version only; no synchronization
  behavior changes).
- Each Python `pyproject.toml` mirrors the same value. These are packaging mirrors, not
  independent version lines: a source distribution must build without files outside its
  package. `.github/scripts/release_version.py` checks all mirrors on every CI run and rejects
  obsolete `tap.version.*` properties or mismatched tags.
- `clients/python/scripts/gen_stubs.py` reads `tap.version` into the generated
  `_gen/engine_version.py`. Regenerate after a release version change; never hand-edit it.
- Gradle generates `ENGINE_VERSION` and `TAP_API_VERSION`; daemon, driver and handshake build
  IDs derive from the shared version. Driver `versionCode` remains major*10000+minor*100+patch.

During 0.x, features/breaking changes increment the minor; fixes increment the patch.
Release candidates use `X.Y.Z-rc.N` (also `alpha.N`/`beta.N`); Python filenames use their
PEP 440 form, such as `X.Y.ZrcN`. Numeric versions are regular GitHub Releases and marked
latest; only explicit pre-release suffixes set GitHub's pre-release flag. The project is
still alpha, with the experimental exceptions documented in `docs/reference/releases.md`.

A shared version is not a wire compatibility mechanism. Keep `API_COMPATIBILITY` and the
client's minimum server-version checks unchanged. Increment the compatibility epoch for
incompatible API changes, not release-only bumps. No device protocol change is needed here.
The optional sync SDK sharing the release number does not force consumers to upgrade it.

## Artifacts on one release

| Asset | Contents |
|---|---|
| `tap-<v>-linux-x86_64`, `tap-<v>-macos-aarch64` | Native server with bundled driver APKs |
| `tap_daemon-<v>-py3-none-<platform>.whl` | The same native server for pip, one per platform ([below](#the-tap-daemon-wheel)) |
| `tap-<v>-server-jvm.zip` | Standalone JVM server, Java 17+ |
| `tap_e2e`, `tap_agent`, `tap_studio`, `tap_watcher`, `tap_explorer`, `tap_test` wheel + sdist | All Python components; Studio/watcher/explorer/test carry their built pages |
| `tap-<v>-maven.zip` | `tap-schema`, `tap-api`, `tap-client`, `tap-junit5`, `tap-sync-sdk` at the same version, in Maven layout |
| `tap-<v>-linux-x86_64.zip`, `tap-<v>-macos-aarch64.zip`, `tap-<v>-jvm.zip` | Complete platform bundles |
| `SHA256SUMS` | Checksums for every downloadable asset |

The JVM server asset has `server-jvm` in its name to avoid colliding with the full JVM
bundle. Inside that bundle it remains `server/tap-<v>-jvm.zip`, as the installer expects.
The Maven zip and bundles need no GitHub token. Maven artifacts also go to GitHub Packages;
Python distributions optionally go to PyPI (`PUBLISH_TO_PYPI=true`, trusted publishing set
up for all four projects). Neither registry needs to be readable to assemble bundles.

### The `tap-daemon` wheel

`scripts/build_daemon_wheel.py` packs each native binary, a small `tap_daemon` module that names its path, and a
`tap` command into a wheel (`packaging/daemon`). It takes the version from `tap.version`, so there is no mirror to
keep. The platform tag is read from the binary: the newest glibc symbol it needs (`manylinux_2_34_x86_64` today)
or the minimum macOS version. CI and the release install the wheel in an empty environment and run it from there
(`.github/scripts/daemon-wheel-smoke.sh`). `tap_e2e.client.find_binary` looks at `TAP_BIN`, then this package,
then `PATH`.

`tap-e2e` names it as the extra `daemon`, for the two platforms that have a wheel, and not as a plain
dependency: nothing is on PyPI, so pip could not resolve it, and every install from a release URL or from the
repository would fail. Turn it into a plain dependency when PyPI publishing is enabled. Before that, register
the name `tap-daemon` there together with the others: until it is ours, the extra must be installed with the
wheel's URL next to it, or pip could fetch a stranger's package. The platform bundles have the binary itself and leave the wheel out.

`release_version.py` also rejects a Python package that asks for a version of `tap-e2e` or `tap-daemon` other
than the release's, so a version bump cannot leave a stale lower bound behind.

## Release pipeline (`.github/workflows/release.yml`)

Entry points:

1. **Automatic:** successful **push-to-main CI** completion. The resolver checks the exact
   SHA's latest CI result, skips superseded main runs, validates every version mirror and
   creates `v<version>` only if untagged. A later commit with the same version cannot move
   the existing tag or republish it. `GITHUB_TOKEN` tag pushes do not create another run.
2. **Explicit `v*` tag push:** also requires successful main CI for the tagged SHA and
   ancestry on `main`.
3. **Recovery:** `gh workflow run Release --ref main -f tag=v0.5.0`. The tag must exist;
   checkout, assets and notes follow that tag, not the dispatch branch. It still checks CI.

A repository-wide release concurrency group prevents two runs from mutating release state
at once. External actions in CI, Docs and Release are pinned to immutable commits. Release
builds disable shared Gradle/Bun caches (including the docs composite action's release mode)
rather than consuming cache entries from ordinary CI. A failed CI run never tags or publishes
anything. Before 0.1.0, main CI failed on rotation restoration (SystemUI rewriting the
rotation lock after restore) and a hierarchy-dump test race; both were fixed, not skipped,
before the release. Do not hide or skip a failing test to release.

Jobs after the resolver:

- **Native matrix:** Linux x86-64 and macOS Apple silicon (macos-15), GraalVM 21 with Gradle
  on JDK 17. Build native images, check version, and run the no-device daemon RPC smoke on
  each platform. APKs are product-flavor resources inside the server.
- **JVM/Maven:** contract/core/daemon/Kotlin tests; JVM zip; all five Maven publications
  staged to a fresh local repository with `-Dmaven.repo.local`. No registry writes yet.
- **Python matrix:** SDK, agent, Studio, watcher, explorer, test tests; generated-stub checks; browser tests
  and builds where applicable; build wheel *from the sdist*, then check the installed version
  and CLI. Both wheel and sdist are staged.
- **Docs:** Markdown guide and generated references from the exact release SHA.
- **Assembly:** `scripts/build-bundle.sh` delegates to `scripts/build_bundle.py`, using only
  this run's staged artifacts. Verify required components, wheel metadata and built pages,
  Maven/POM versions and internal dependency versions, then construct bundles and checksums.
  No newest-family lookup or downloading from partially published releases. The complete
  asset directory is uploaded as `release-complete` before any external publication.
- **Smoke:** `.github/scripts/bundle-smoke/run.sh` unpacks the Linux bundle from
  `release-complete` on an API 34 emulator, installs it with `install.sh`, runs one test against
  the fixture app, and checks that a failing copy leaves a screenshot and a hierarchy. The fixture
  app and the test are not in the bundles (owner's decision, 2026-12-25). Publication needs this
  job, so a failure leaves no draft, no Maven or PyPI upload and no public release. The tag already
  exists by then: re-run the failed job after a runner problem, or bump the version after a fix.
  The script and the test come from the workflow's commit, so a fault in them is fixed on `main` and the
  same tag resumed.
  Its artifacts, server log and logcat are uploaded as `bundle-smoke-failure`. The macOS and JVM
  bundles are not run.
  0.5.0 is the one exception to bumping: this job stopped it before anything was published, and the
  owner chose to recreate the unused tag on the fixed commit (2026-12-27).
- **Publication:** create/resume a **draft** release, upload all assets, publish those exact
  staged Maven bytes (no rebuild), optionally publish Python distributions, then make the
  release public and verify every public asset URL. A published release is never clobbered.

`publish_maven.py` checks existing files before writing: identical files are retained,
missing files uploaded and read back, conflicting bytes rejected. This permits recovery
from a partially uploaded package without replacing a published file. Only explicit
version coordinates are published; unversioned Maven latest metadata is not needed by the
supported pinned dependencies. Optional PyPI retries skip existing versions; they never
replace them. A failure before the final visibility change leaves a draft, not a public
release with missing download bundles. Registries are not a transaction: an upload failure
can leave some packages visible before the GitHub Release is made public.

**Never move a release tag.** Retry its failed workflow or dispatch its exact tag. If a code
change is needed after tagging, bump the shared version and ship a new tag. If the final URL
check fails after publication, repair access/transient errors, not asset bytes. A recovery
run skips an already-public release; if publication succeeded but the final URL check or Docs
dispatch failed, repair the access/transient issue and run `gh workflow run Docs --ref main`.

## Shipping and validation

1. Bump `tap.version` and all four Python mirrors together, regenerate SDK stubs, update
   changelog and public install/download links. Commit code, generated files, tests and docs
   together on a branch, and merge through a PR after its checks pass.
2. Main CI must pass, including device and native lanes. The release workflow then tags and
   publishes the version automatically; a version-preparation commit alone is not a release.
3. Wait for Release to succeed. Check `gh release view v0.5.0`, all three bundle downloads,
   `SHA256SUMS`, and the website's Download page.
4. For an interrupted run, use the recovery dispatch above; do not manually create per-family
   or bundle tags.

Local checks for release tooling (Python 3.11+, actionlint and ShellCheck on PATH;
no device or credentials). Actionlint silently skips shell validation without ShellCheck,
so check its presence explicitly, as the hosted job does:

```bash
python .github/scripts/release_version.py v0.5.0
python -m unittest discover -s .github/scripts/tests -v
shellcheck --version
actionlint -shellcheck "$(command -v shellcheck)"
```

The regression suite tests tag/mirror rejection, main-CI gating, immutable/resumable
publication, every bundle's contents/checksums/modes and website download asset names.
A real local Gradle staging build additionally proves all POMs and artifacts use 0.5.0.
No local device matrix is required for this release-tooling change unless requested.

## CI and documentation deployment

`ci.yml` runs on PRs, main pushes and manual dispatch:

- Release tooling: version validation, publication/packaging tests, pinned actionlint.
- API contract: buf lint/breaking and generated Python stub checks.
- JVM: unit tests, driver/fixture APKs, daemon/validation distributions, local Maven POMs.
- Python 3.10/3.13: SDK and agent tests and wheels.
- Studio/watcher/explorer/test 3.10/3.13: generated code, browser tests/builds, backend tests and wheels.
- Device tests (API 34 emulator): the smoke lane, or both client suites in full on two emulators
  when `tap.version` has no tag or the run is manual. A release therefore publishes only from a
  commit that passed the full lanes. Neither includes the local fault-injection validation
  matrix. The device tests must stay enabled.
- Native image on both PRs and main: build and no-device CLI/RPC smokes to catch compiler and
  reflection metadata failures before merge.

Gradle caches are enabled; `setup-gradle` saves on main and PRs restore read-only. Device
jobs build their own distributions. Local API 29 hardware and fault-injection/reboot tests
remain outside CI; never run reboot tests on shared devices without approval.

PRs and main use the same validation-job definitions, including native compilation. A
regression test rejects job-level event/branch filters in `ci.yml` and requires the native
build and both smoke scripts. Release/publication and Pages deployment remain separately gated
on main and public assets. Runner scheduling and cache availability can still differ; parity
of commands cannot make a racy test deterministic, so fake-time tests must synchronize on the
operation they observe, not on a preceding callback.

`docs.yml` builds the guide and generated references through `scripts/build-docs.sh`, uploads
site/Markdown artifacts, and deploys main to <https://noamcohen48.github.io/tap/> when
`DEPLOY_DOCS=true` and GitHub Pages uses Actions. Deployment also requires the current
version's release to be public: a missing tag or a draft is not enough. Release explicitly
dispatches Docs after the public URL checks pass, because `GITHUB_TOKEN` release events do not
start other workflows. This prevents publishing download links ahead of their assets.
Website buttons and install snippets target `v0.5.0`, the version the unified pipeline will
publish after main CI passes. The deployment gate keeps these links off the hosted site until
the release is public. Product labels in the site
are **Tap agent** and **Tap watcher**; CLI/package names stay unchanged.

## Repository settings and remaining limits

- `main` changes through PRs only. Release tag protection must cover **`v*`** as well as
  historical `*/v*` tags; never force-update a protected tag.
- GitHub Packages readers need `read:packages`; bundled/local Maven repositories do not.
- PyPI remains opt-in; registering trusted publishers is required before enabling it.
- Windows uses the JVM bundle; no Windows native build is provided.
- Native builds and registry uploads require hosted CI.
- Maven Central, Windows native builds, signed binaries and an offline installer remain
  outside this change.

## Preparation: 0.5.0 (2026-12-27)

Release preparation, not a published release or a tag. All version mirrors and the generated
Python engine baseline are 0.5.0. The `tap.v1` API compatibility epoch is 4 (`StopRecording`
streams, log markers and Wi-Fi networks are objects), so 0.4.0 clients and servers refuse 0.5.0
ones; the device protocol stays 5.3. The five tools require SDK 0.5.0 (the metadata test's floor).
The local device matrix, `:host:validation:deviceTest` and reboot checks were not run for this bump;
main CI (including its emulator lane) and the release workflow gate publication.

## Preparation: 0.4.0 (2026-12-23)

Release preparation, not a published release or a tag. All version mirrors and the generated
Python engine baseline are 0.4.0. The `tap.v1` API compatibility epoch is 3 (visual checkpoints
gave way to kept screens), so 0.3.0 clients and servers refuse 0.4.0 ones; the device protocol
stays 5.3. Agent/Studio/watcher require SDK 0.4.0 (the metadata test's floor). The local device
matrix, `:host:validation:deviceTest` and reboot checks were not run for this bump; main CI
(including its emulator lane) and the release workflow gate publication.

## Preparation: 0.3.0 (2026-11-22)

Release preparation, not a published release or a tag. All version mirrors and the generated
Python engine baseline are 0.3.0. The `tap.v1` API compatibility epoch is 2 (snapshot nodes'
`window_type` became the server's `window_kind`), so 0.2.0 clients and servers refuse 0.3.0 ones;
the device protocol stays 5.3. Agent/Studio/watcher require SDK 0.3.0 (the metadata test's floor).
Verified before the bump on the API 34 emulator and the Samsung API 29 phone: the Kotlin fixture
suite (47 passed, 2 skipped), the Python device suite (45 passed, 1 skipped; `test_motion` once
measured 1.99 s of its 2 s and passed on the rerun) and a tap-agent smoke of key press modes,
`ime-with-hard-keyboard` restore, window kinds, snapshot keyboard/bar views and `editable=true`.
`:host:validation:deviceTest` and reboot checks were not run; main CI and the release workflow
gate publication.

## Preparation: 0.2.0 (2026-11-20)

This is release preparation, not a published release or a new tag. All version mirrors and the
generated Python engine baseline are 0.2.0. Agent/Studio/watcher require SDK 0.2.0: their logs,
app-death and condition-wait messages are absent from 0.1.0. A metadata regression test guards
the minimum; an isolated environment installed all four wheels built from source distributions.
The installed agent prints the same packaged skill as the source.

The hygiene audit found no substantiated tracked spam or build artifacts. Historical decisions
and demos are retained; untracked session exports and existing worktrees in the primary checkout
were not deleted. README and website install instructions, missing release notes, agent skill,
MCP instructions and command help are aligned. The site built strictly with all references;
local Chromium checks covered the home/download pages and a 390px home view (no overflow or
broken images). Public 0.2.0 asset URLs are not claimed available before publication.

Local checks passed: JVM unit suites and Android lint; Python SDK/agent/Studio/watcher unit
suites (311/342/616/27 passed, four opt-in agent tests skipped); browser tests (Studio 183,
watcher 39), type checks and builds; generated bindings and buf lint; 26 release-tooling tests;
all five staged Maven POMs at 0.2.0; native compilation and CLI/RPC smokes on GraalVM 21.0.2.
The native check uncovered main CI's crash-log coroutine compiler failure, fixed and recorded
in `app-deaths.md` without skipping checks or changing toolchains.

The first push surfaced six open Dependabot alerts, all for Vite 8.3.0–8.3.2 (including one
high severity). Both pages now pin Vite 8.3.3, the first patched version, with narrowly
regenerated locks. A manifest-and-resolution regression check prevents restoring a vulnerable
version; the release-tooling suite now has 26 tests. These are build/development-server
advisories, not evidence of a vulnerability in the shipped static pages. Default-branch alerts
remain open until the patched change lands and GitHub refreshes its dependency graph. Both
web test/build suites and backend suites passed again; rebuilt wheels contained exactly the
patched static assets, and the installed-wheel Studio phone smoke passed again.

Physical device: Samsung SM-J810G, API 29, serial `85e49002`. The Kotlin fixture suite passed
45 tests (four skips: two-device cases, API 31 approximate location and a deliberate no-match
criteria case). Non-reboot host validation passed 52 tests (two skips: two-device transport
isolation and opt-in passive video). The native 0.2.0 Python device suite passed 43 tests with
two skips; an explicit one-device pytest matrix case passed separately. The installed-wheel
agent smoke passed attach, launch, snapshot refs, tap/settle, waits, log markers and exports.

The installed-wheel Studio smoke passed a ten-step record/export/reopen/replay flow and clean
SIGTERM shutdown; its exported recording also replayed through the SDK. A native/installed-SDK
smoke collected 24 unique fixture rows with one scroll, stopped at `SCROLL_LIMIT` and retained
`NOT_GUARANTEED` coverage; a `temporary_settings(font_scale=1.2)` block restored its entry value.
The separately opted-in passive-video test passed with the checksum-verified scrcpy 4.1 server
(tag resolves to the audited `2926c06c`): first key frame 1749 ms, ten frames decoded, child,
private forward and JAR removed. The system scrcpy is 5.0.1 and was not substituted for the
pinned server. Final native `devices`/`sessions`/`doctor` checks showed the phone free and clean,
no sessions, and no forwards; the daemon was stopped.

The first Studio smoke invocation lacked the installed wheel's executable directory on `PATH`;
it failed before launching Studio and passed with that directory supplied. No product check
was hidden or skipped to make the candidate pass. Reboot and two-device checks were not run.
Hosted cross-platform builds, emulator CI, registries and public download checks remain release
gates.

## Fake-clock test release gate (2026-11-20)

The first main CI after the 0.2.0 preparation (run 44729512327) passed the emulator lane but
failed `CommandPipelineTest.sleepFollowsTheInjectedClockAndEndsOnCancel`; Release was correctly
skipped and no 0.2.0 tag was created. The same test had passed on the PR. Its readiness latch
was signalled before `sleep` calculated its deadline: a fast fake-clock advance could instead
become the sleep's start time, leaving it waiting for an advance that never came.

The test clock now observes captured reads. Readiness is signalled at the first sleep poll,
after the start and remaining-budget reads have established the deadline. Capturing the value
before signalling also prevents the main thread's advance from changing that in-flight read.
The cancellation half uses the existing bounded running-command wait. No production clock,
sleep, cancellation or command behavior changes. The complete 39-test command-engine suite
and 25 forced executions of the affected test passed locally; nothing was skipped or retried
as a release workaround.

## Release record: 0.1.0 (2026-11-08)

- Release run 42424130991 succeeded on `main` CI's success for 397afd49; it created tag
  `v0.1.0` there and made the release public (latest, not a pre-release).
- 16 assets: native `linux-x86_64` and `macos-aarch64` servers, `server-jvm.zip`, the three
  platform bundles, `maven.zip`, wheel + sdist for `tap-e2e`, `tap-agent`, `tap-studio` and
  `tap-watcher`, and `SHA256SUMS`. Checksums verified after download; the Linux binary
  reports `tap daemon 0.1.0`.
- GitHub Packages: `tap-schema`, `tap-api`, `tap-client`, `tap-junit5` and `tap-sync-sdk` at 0.1.0.
- PyPI: not published (`PUBLISH_TO_PYPI` unset; trusted publishers not registered).
- Docs run 42425277388, dispatched by Release, deployed the site; every Download-page and
  install-snippet link to `v0.1.0` returns 200.
