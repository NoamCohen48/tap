## Why a step failed

A failed step prints an evidence id. `evidence ID` shows the screen as it was at that moment, which a new
`snapshot` cannot; its nodes have no refs. Read it before `release`.

```sh
tap-agent history --last 30s --logs --details                    # first look after anything unexpected
tap-agent history --last-action --priority warn                  # log since the newest step
tap-agent history --last 5m --package com.shop --grep 'timeout'  # also --tag
tap-agent history mark before-login                              # later: --since-marker before-login
```

Calls, crashes and logs are kept by themselves, also after `release`. `GAP` or `WARNING` means that evidence is
missing, not that nothing happened. A step whose outcome is `unknown` may have happened.

## Collecting evidence

- `capture --name NAME` saves the screen, hierarchy, app state, logs and history now. When the screen matters, do it
  first: it cannot be recovered later.
- `record-screens on` keeps the screen before every input, for a flow to go through later (`history` lists them,
  `evidence ID` shows one). It slows inputs: turn it off again.
- `history keep start NAME` … `history keep stop NAME` protects a long session's history; read it with
  `history --kept NAME`.

Pictures are never redacted. `history redact REGEX` hides matching text in the logs.
