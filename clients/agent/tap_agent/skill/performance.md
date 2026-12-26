## Which tool

| Question | Commands |
|---|---|
| Slow or janky screen | `perf start PACKAGE`, use the app, `perf stop` |
| Memory over time | the same, with `perf start PACKAGE --memory-interval 1s` |
| Why it is slow, slow launch | `trace start --app PACKAGE`, use the app, `trace stop`, then `analyze trace FILE --startups` or `--frames PACKAGE` or `--sql QUERY` |
| Busy CPU | `profile start PACKAGE`, use the app, `profile stop`, then `analyze profile FILE --main-thread` |
| Memory leak | `heap PACKAGE --gc`, then `analyze leaks FILE` |
| Native memory | `trace start --native-heap PACKAGE` |
| Launch time | `app launch-times PACKAGE` |

- `heap` needs a debuggable app (or system image); `profile` and the heap options of `trace` a debuggable or profileable one.
- One of each runs at a time. Stop it before `release`, or the result is lost. If the answer to a start
  or stop is lost, do not repeat it blindly.
- For a minified build give `--mapping mapping.txt` to `analyze`.
- `profile --method-trace --every-call` slows the app a lot: do not trust its times.
- Traces and heap dumps can hold personal data and are not redacted.
