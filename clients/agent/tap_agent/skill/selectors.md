## Selectors, lists and waiting

`text`, `desc`, `hint`, `class` and `pkg` take a mode: `text:starts_with=Order`, `text:ends_with=`,
`text:contains=`, `"text:regex=Order \d+"` (the whole string; quoted, or the backslash is lost). `text:ignore_case=Sign in` matches a button shown in
capitals. For any/all groups and relations write JSON (`parent`, `ancestor`, `child`, `descendant`); `index`
works on the outermost selector only.

```sh
tap-agent tap '{"text":"Save","enabled":true,"ancestor":{"id":"dialog"}}'
tap-agent exists text=Pay --reachable           # without --reachable also true behind a dialog
tap-agent inspect id=email                      # one node's full state
tap-agent wait text=Loading --gone --timeout 30s
tap-agent wait id=pay --until enabled=true
tap-agent wait id=pay --state reachable         # until a tap would land on it
tap-agent wait id=row --state count --value 3
tap-agent elements id=title,pkg=com.shop --texts   # every match on the screen in one call
```

An empty field's text may be its hint.

## Long lists

Only what is on the screen can be read. `scroll-until LIST TARGET` looks for one item; that it fails does not
prove the item is missing. To read a whole list, alternate `elements` and `scroll`, with a limit, and drop
duplicates by something unique to a row. Stop when `scroll` says `at the end`; `end unknown` is not the end.
