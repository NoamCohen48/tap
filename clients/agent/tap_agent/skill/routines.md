## Saved routines

A routine is a task worked out once that runs again in one call. `attach` lists this project's: look there before
you work a task out.

```sh
tap-agent replay                                     # lists them
tap-agent replay log-in --value user=bob@example.com
```

A replay runs for real: one that creates an order creates another. That it passed means its steps ran and its last
`wait` held; judge your goal by the screen it prints. When it stops, go on by hand from the screen it shows. Do not
start over blindly, and never repeat a step that may have reached the device.

Save a task that is likely to come up again:

```sh
tap-agent do --save log-in --about "Logs in with the test account" \
  --value user=ada@example.com --value password=hunter2 \
  'app cold-launch com.shop' 'tap "text=Log in"' 'fill id=email {user}' \
  'fill id=password {password} --sensitive' 'tap id=submit' 'wait text=Orders'
```

- Saving runs the steps for real too: use throwaway values.
- Start with `app cold-launch`, end with a `wait` for what shows success, use selectors, at most 20 steps.
- A replay checks only the window and the target. Before a step that depends on more, such as a payment, add a
  `wait` for it: `wait "text=Total: 5.00"`.
- A `{name}` in a `--sensitive` step is a secret: the file keeps only its name, and a replay takes it from `--value`
  or `TAP_SECRET_PASSWORD`.
- If a replay stops only because a page title is data ("Good morning"), save the same steps again.
- The file is `tap-routines/NAME.json` in the repository.
