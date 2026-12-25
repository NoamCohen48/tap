# Other test runners

!!! warning "Experimental"
    The file and the events on this page may change in any release while Tap test is experimental.

Tap test runs pytest by itself. For any other test framework, you give it one command that can list the
tests and run them. The command can be a script in any language.

Put a `tap-test.toml` in the folder where you start `tap-test`:

```toml
[runner]
command = ["./my-runner"]
watch = ["src/**/*.kt", "build.gradle.kts"]
```

Both keys are required.

| Key | Meaning |
|---|---|
| `command` | the command, as a list of words. It starts in this folder |
| `watch` | the files whose change makes results **old** and runs tests again, relative to this folder. `**/` is any number of folders |

Hidden folders and those named `build`, `dist`, `node_modules`, `venv` or `tap-artifacts` are never looked
at. For a file there, or outside this folder, such as an APK, use `--also-watch`.

`tap-test` reads the file once, when it starts, and only from the current folder. `PATH`, `--python` and
options after `--` are for pytest, so they are refused here.

## What the command must do

`tap-test` adds words to your command:

| Called as | What it does |
|---|---|
| `./my-runner list` | tells every test, runs none |
| `./my-runner run` | runs every test |
| `./my-runner run ID ID …` | runs these tests; the ids are the ones it listed |

While it works, it appends events to the file that the environment variable `TAP_TEST_EVENTS` names: one
JSON object per line. Write each event when it happens, so that the page can follow. Several processes may
write to the file: each opens it for appending and writes a whole line at once. Without the variable,
someone started the command in a terminal: run the tests and write no events.

When someone names apps in **Keep screens of**, the command gets them in `TAP_SCREENS`, separated by commas.
Tap's pytest plugin and JUnit extension read it.

`list` also runs again after every save, so keep it fast.

What `run` prints is shown under **Runner output**. What `list` prints is shown only when it gives no full
list. The exit code does not decide any result.

**Stop** interrupts the command and everything it started (`SIGINT`), as Ctrl-C does. What is still there
after 10 seconds is ended. This includes a Tap server that your command started, so start the server before
`tap-test`.

To try your command without the page, name a file yourself and read it:

```console
TAP_TEST_EVENTS=/tmp/events ./my-runner list; cat /tmp/events
```

## Events

| `type` | Fields | When |
|---|---|---|
| `test` | `id`, `name`, `file`, `line`, `group`, `uses_device` | `list`: once for each test. `run`: a test that `list` could not know |
| `collect_error` | `file`, `text` | a file whose tests cannot be listed. Its earlier tests stay on the page |
| `listed` | | `list`: after the last test. Without it the list counts as broken off |
| `start` | `id` | a test starts. Leave it out if you learn of a test only when it has ended |
| `failure` | `id`, `message`, `text`, `file`, `line` | why it fails, before its `finish`; `text` is the long form |
| `finish` | `id`, `outcome`, `message`, `duration_ms` | it ended: `passed`, `failed` or `skipped`; `message` is why, if no `failure` said it. `duration_ms` replaces the time since `start` |
| `session` | `root`, `apps` | optional, first: another folder that file names are relative to, and the apps whose screens your tests keep by their own settings, for the page's **Keep screens of** |

Only `id`, `outcome`, and the two fields of `collect_error` are required. Leave out a field you have no value
for: `null` is refused. An `id` must be the same in every run. `file` is relative to the folder, and that of a
`failure` may be absolute. `group` is the class or suite. An event with an unknown type or field stops the
run, and the page says which line was wrong.

A test that was started and never finished is shown as incomplete. When selected tests were never started,
the page says how many.

Two cases to think about:

- **The tests do not compile.** Print the compiler's errors and exit without `listed`. The page shows them and
  keeps the tests and results it has.
- **Cases that are known only while running**, such as those of a parameterised test. The simplest way is to
  report them as one test, which fails if a case fails. If you tell each as a `test` during `run`, it has a row
  of its own until the next `list`.

## Example

A complete runner for Python's `unittest`:

```python
#!/usr/bin/env python3
import inspect, json, os, sys, traceback, unittest


def tell(type, **fields):
    if path := os.environ.get("TAP_TEST_EVENTS"):
        with open(path, "a") as file:
            file.write(json.dumps({"type": type, **fields}) + "\n")


def tests_in(suite):
    for each in suite:
        yield from tests_in(each) if isinstance(each, unittest.TestSuite) else [each]


class Result(unittest.TextTestResult):
    def startTest(self, test):
        super().startTest(test)
        self.outcome, self.reason = "passed", ""
        tell("start", id=test.id())

    def addFailure(self, test, error):
        super().addFailure(test, error)
        self.outcome = "failed"
        tell("failure", id=test.id(), message=str(error[1]), text=self.failures[-1][1])

    def addError(self, test, error):
        super().addError(test, error)
        if isinstance(test, unittest.TestCase):
            self.outcome = "failed"
            tell("failure", id=test.id(), message=str(error[1]), text=self.errors[-1][1])
            return
        # "setUpClass (test_cart.CartTest)": every test of that class or module fails.
        where = test.id().partition("(")[2].rstrip(")") + "."
        for each in chosen:
            if each.startswith(where):
                tell("failure", id=each, message=str(error[1]), text=self.errors[-1][1])
                tell("finish", id=each, outcome="failed")

    def addSubTest(self, test, subtest, error):
        super().addSubTest(test, subtest, error)
        if error:
            self.outcome = "failed"
            tell("failure", id=test.id(), message=f"{subtest}: {error[1]}", text="".join(traceback.format_exception(*error)))

    def addUnexpectedSuccess(self, test):
        super().addUnexpectedSuccess(test)
        self.outcome, self.reason = "failed", "It was expected to fail"

    def addSkip(self, test, reason):
        super().addSkip(test, reason)
        self.outcome, self.reason = "skipped", reason

    def stopTest(self, test):
        super().stopTest(test)
        tell("finish", id=test.id(), outcome=self.outcome, message=self.reason)


action, *ids = sys.argv[1:]
sys.path.insert(0, os.getcwd())
loader = unittest.TestLoader()
if action == "list":
    for test in tests_in(loader.discover(".")):
        method = getattr(test, test._testMethodName)
        tell(
            "test", id=test.id(), name=test._testMethodName, group=type(test).__name__,
            file=os.path.relpath(inspect.getsourcefile(type(test))), line=inspect.getsourcelines(method)[1],
        )
    if loader.errors:
        sys.exit("\n".join(loader.errors))
    tell("listed")
else:
    suite = loader.loadTestsFromNames(ids) if ids else loader.discover(".")
    chosen = [test.id() for test in tests_in(suite)]
    unittest.TextTestRunner(resultclass=Result).run(suite)
```

## Steps and screens

The events give the page the list, the results and the output, in any language. The steps of a test come
from the Tap server, so they need tests that use a Tap SDK, and an SDK that tells the server which test holds
a device.

| Your tests use | Steps and screens |
|---|---|
| the Python SDK with pytest | yes, without a `tap-test.toml` |
| the Python SDK with another framework | not yet: the SDK has no public call for it |
| the Kotlin SDK, with JUnit or another framework | not yet |
| no Tap SDK | no |

An SDK does this with `TestService.BeginTest` when a test has its devices and `TestService.EndTest` before it
gives them back, see [`test.proto`](https://github.com/NoamCohen48/tap/blob/main/contracts/proto/test.proto).
The test's `id` there must be the one in the events, and `project` the absolute path of the folder.
