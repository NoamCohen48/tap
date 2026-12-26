## Saved routines

A routine is a task that was worked out once and runs again in one call. `attach` lists the ones this
project has: **look there before you work a task out.** `tap-agent replay` lists them all.

```sh
tap-agent replay log-in                              # the values it was saved with
tap-agent replay log-in --value user=bob@example.com
```

A replay starts the app afresh, runs the steps and ends with a `wait` as its check. It tells you that
the steps ran and that the check held, not that your goal is met: judge that by the screen it prints.
It acts for real each time, so a routine that creates something creates another one.

It stops before an input whose window, target or switch is not as it was, and prints the reason, the
steps that ran and the screen. Go on from that screen by hand. Do not replay from the start blindly, and
never repeat a step that "may or may not have reached the device".

Save a task that is likely to come up again, once you know its steps:

```sh
tap-agent do --save log-in --about "Logs in with the test account" \
  --value user=ada@example.com --value password=hunter2 \
  'app cold-launch com.shop' 'tap "text=Log in"' 'fill id=email {user}' \
  'fill id=password {password} --sensitive' 'tap id=submit' 'wait text=Orders'
```

- **Saving runs the steps for real**, and keeps them only when all of them ran. For a task that creates
  something, use a throwaway value.
- First `app cold-launch PACKAGE` (after `app clear PACKAGE` if it needs a clean start), last a `wait` for
  what shows that it worked. At most 20 steps.
- Selectors, not refs or positions. `type` and Enter name their field: `type id=q TEXT`, `submit id=q`.
- A replay compares the window, its title and the target, not the rest of the page. Before an input that
  depends on it, such as a payment, add a `wait` for what must be there: `wait "text=Total: $5"`.
- `{name}` stands for a `--value`, in typed text and in selectors. In a `--sensitive` step it is a secret: the
  file keeps only its name, and a replay takes it from `--value` or from `TAP_SECRET_PASSWORD`.
- If a replay stops only because a page's title is data ("Good morning"), save the same steps again: a title
  that differed between the two runs no longer counts.
- The file is `tap-routines/NAME.json` at the root of the Git checkout. Read, rename or delete it as any file.
