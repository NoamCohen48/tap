"""Hand-written examples and notes for the one-page tap-agent command reference.

gen_reference_page.py takes everything else (summaries, usage, options, MCP tools, grouping)
from the CLI parser, the MCP server and gen_reference.GROUPS. clients/agent/tests/
test_reference_page.py fails when a verb has no example or an example no longer parses, so
these stay in step with the CLI. Outputs follow the real formats, recorded on an API 34
emulator; the app (`com.shop`) is made up so the examples read as one session.
"""

from __future__ import annotations

# verb -> [(command line, output)]. An empty output prints no output block.
EXAMPLES: dict[str, list[tuple[str, str]]] = {
    "activity-stack": [("tap-agent activity-stack", "")],
    "fragment-stack": [("tap-agent fragment-stack com.shop", "")],
    "list-services": [("tap-agent list-services com.shop", "")],
    "list-jobs": [("tap-agent list-jobs com.shop", "")],
    "list-alarms": [("tap-agent list-alarms com.shop", "")],
    "list-exit-reasons": [("tap-agent list-exit-reasons com.shop", "")],
    "list-wake-locks": [("tap-agent list-wake-locks com.shop", "")],
    "audio-usage": [("tap-agent audio-usage com.shop", "")],
    "list-location-requests": [("tap-agent list-location-requests com.shop", "")],
    "list-sensor-listeners": [("tap-agent list-sensor-listeners com.shop", "")],
    "list-app-ops": [("tap-agent list-app-ops com.shop", "")],
    "create-contact": [("tap-agent create-contact 'Ann Lee' --phone +15550100 --email work:ann@example.com", "")],
    "create-calendar-event": [
        ("tap-agent create-calendar-event 'Stand-up' 2026-05-04T09:30 --reminder 10", ""),
        ("tap-agent create-calendar-event Holiday 2026-05-04 2026-05-07", ""),
    ],
    "create-call": [("tap-agent create-call +15550100 missed --name 'Ann Lee'", "")],
    "create-message": [("tap-agent create-message BANK 'Your code is 1234'", "")],
    "update-contact": [("tap-agent update-contact 12 --name 'Ann Cohen' --starred", "")],
    "update-calendar-event": [("tap-agent update-calendar-event 7 --start 2026-05-04T15:00", "")],
    "update-call": [("tap-agent update-call 3 --type missed", "")],
    "update-message": [("tap-agent update-message 5 --read", "")],
    "list-device-data": [("tap-agent list-device-data contacts", "")],
    "delete-device-data": [("tap-agent delete-device-data contacts 12", "deleted 12 from the device's contacts")],
    "kill-background-app": [("tap-agent kill-background-app com.shop", "")],
    "run-job": [("tap-agent run-job com.shop 7", "")],
    "set-doze": [("tap-agent set-doze true", "")],
    "set-standby-bucket": [("tap-agent set-standby-bucket com.shop RARE", "")],
    "unplug-battery": [("tap-agent unplug-battery", "")],
    "set-battery-level": [("tap-agent set-battery-level 42", "")],
    "send-trim-memory": [("tap-agent send-trim-memory com.shop BACKGROUND", "")],
    "start-intent-activity": [("tap-agent start-intent-activity '{\"action\":\"android.settings.SETTINGS\"}'", "")],
    "send-broadcast": [("tap-agent send-broadcast '{\"action\":\"com.shop.REFRESH\",\"package_name\":\"com.shop\"}'", "")],
    "start-intent-service": [("tap-agent start-intent-service '{\"component\":{\"package_name\":\"com.shop\",\"class_name\":\".SyncService\"}}'", "")],
    "stop-intent-service": [("tap-agent stop-intent-service '{\"component\":{\"package_name\":\"com.shop\",\"class_name\":\".SyncService\"}}'", "")],
    # Sessions and devices
    "devices": [
        ("tap-agent devices",
         "85e49002  FREE  API 29  samsung SM-J810G  physical\n"
         "emulator-5554  LEASED  API 34  Google sdk_gphone64_x86_64  emulator  held by 'agent-shop-3f9a1c'"),
        ("tap-agent devices unquarantine 85e49002", "85e49002 is not quarantined; nothing to do"),
    ],
    "avds": [("tap-agent avds", "Medium_Phone")],
    "emulator-start": [
        ("tap-agent emulator-start Medium_Phone 5558 --headless",
         '{"id": "47a7fd4a-2b9f-4cee-956c-2e6aed6ce10d", "serial": "emulator-5558"}'),
    ],
    "emulator-wait": [("tap-agent emulator-wait 47a7fd4a-2b9f-4cee-956c-2e6aed6ce10d", "emulator-5558")],
    "emulator-stop": [("tap-agent emulator-stop 47a7fd4a-2b9f-4cee-956c-2e6aed6ce10d", "emulator stopped")],
    "emulator-network": [("tap-agent emulator-network --min-ms 60 --max-ms 80", "")],
    "emulator-camera": [("tap-agent emulator-camera table --png fixture.png --default-baseline", "set table camera poster")],
    "emulator-action": [("tap-agent emulator-action battery-capacity --capacity-percent 67", "")],
    "attach": [
        ("tap-agent attach emulator-5554", "attached emulator-5554 to session 'agent-shop-3f9a1c', idle timeout 15m"),
        ("tap-agent attach 85e49002 --wait-for-device 2m --idle 30m",
         "attached 85e49002 to session 'agent-shop-3f9a1c', idle timeout 30m"),
    ],
    "sessions": [("tap-agent sessions", "agent-shop-3f9a1c  idle 2s of 15m  emulator-5554\nci  idle 4m of 15m  85e49002")],
    "detach": [("tap-agent detach -d 85e49002", "detached 85e49002 from session 'agent-shop-3f9a1c'")],
    "release": [("tap-agent release", "released session 'agent-shop-3f9a1c' (detached emulator-5554)")],
    "run": [
        ("tap-agent run variables", ""),
        ("tap-agent run -c 'print([d.serial for d in devices])'", ""),
        ("tap-agent run --device emulator-5554 -c 'device.press_back()'",
         "run -c on emulator-5554 (session 'run-1234-b456c789') exited 0 · 1 logged calls, 0 failed"),
        ("tap-agent run --keep --for 90s flow.py --checkout", ""),
    ],
    "server-info": [
        ("tap-agent server-info",
         "daemon version     0.5.0\n"
         "protocol version   5.3\n"
         "adb executable     adb\n"
         "state dir          /home/me/.tap\n"
         "driver available   yes\n"
         "defaults           action 10, wait 10, lifecycle 30, idle_stable 0.2, acquire 300\n"
         "api compatibility  2"),
    ],
    "device-info": [
        ("tap-agent device-info",
         "api-level            34\n"
         "model                sdk_gphone64_x86_64\n"
         "display-width        1080\n"
         "display-height       2400\n"
         "display-rotation     NATURAL\n"
         "current-package      com.shop\n"
         "screen-on            yes\n"
         "keyguard-locked      no\n"
         "keyboard-shown       no\n"
         "foreground-activity  com.shop/com.shop.CheckoutActivity\n"
         "animations           on\n"
         "dark-mode            off\n"
         "font-scale           1\n"
         "density              420 dpi\n"
         "…"),
    ],
    "capabilities": [
        ("tap-agent capabilities",
         "TAP  SUPPORTED  Execution-time checks and Android acceptance still apply.\n"
         "DISMISS_KEYGUARD  CONDITIONAL  Only a keyguard without a PIN, pattern or password can be dismissed. …\n"
         "KEYBOARD_IME_ACTION  CONDITIONAL  Requires Android API 30; device API 34. …\n"
         "RECORD_AUDIO_PLAYBACK  CONDITIONAL  Requires Android API 33; device API 34. …\n"
         "…"),
    ],
    # Reading the screen
    "snapshot": [
        ("tap-agent snapshot",
         "# com.shop · window 1\n"
         '@e1  [TextView]  "Checkout"\n'
         '@e2  [EditText]  empty  hint="Email"  id=email  accepts=tap,long-tap,edit\n'
         '@e3  [CheckBox]  "Save card"  accepts=tap\n'
         '@e4  [Button]  "PAY $12.40"  id=pay  accepts=tap\n'
         "# com.android.systemui · window 2 · status bar (6 nodes, collapsed)"),
        ("tap-agent snapshot -i --package com.shop",
         "# com.shop · window 1\n"
         '@e2  [EditText]  empty  hint="Email"  id=email  accepts=tap,long-tap,edit\n'
         '@e3  [CheckBox]  "Save card"  accepts=tap\n'
         '@e4  [Button]  "PAY $12.40"  id=pay  accepts=tap'),
    ],
    "inspect": [
        ("tap-agent inspect @e2",
         '[EditText]  empty  hint="Email"  id=email\n'
         "package   com.shop\n"
         "bounds    [63,126][1017,244]\n"
         "state     enabled clickable long-clickable focusable\n"
         "actions   show-on-screen, select, clear-selection, focus"),
    ],
    "exists": [("tap-agent exists text~=Pay", "yes"), ("tap-agent exists text=Receipt", "no"),
               ("tap-agent exists text=Cart --reachable", "no")],
    "count": [("tap-agent count class=EditText", "2")],
    "elements": [
        ("tap-agent elements class=EditText",
         '[EditText]  "me@example.com"  hint="Email"  id=email\n[EditText]  empty  hint="Card number"  id=card'),
        ("tap-agent elements class=Button --texts", '"PAY $12.40"\n"CANCEL"'),
    ],
    "settle": [
        ("tap-agent settle",
         "# com.shop · window 1\n"
         '+ @e6  [TextView]  "Paid. Receipt #4471"\n'
         '+ @e7  [Button]  "DONE"  id=done  accepts=tap\n'
         "# removed\n"
         '- @e4  [Button]  "PAY $12.40"  id=pay  accepts=tap'),
        ("tap-agent settle --signal pixels --stable-for 1", "(no change)"),
    ],
    "wait": [
        ("tap-agent wait text~=Receipt",
         "text~=Receipt is visible\n"
         "# com.shop · window 1\n"
         '+ @e6  [TextView]  "Paid. Receipt #4471"\n'
         "# removed\n"
         '- @e5  [TextView]  "Paying…"'),
        ("tap-agent wait text=Loading --gone --no-settle", "text=Loading is gone"),
        ("tap-agent wait id=pay --state enabled", "id=pay is enabled\n(no change)"),
        ("tap-agent wait id=pay --until enabled=true,text~=Pay --no-settle", "id=pay satisfies enabled=true,text~=Pay"),
    ],
    "activity": [("tap-agent activity", "com.shop/com.shop.CheckoutActivity")],
    "screenshot": [("tap-agent screenshot -o checkout.png", "checkout.png")],
    "record-screens": [
        ("tap-agent record-screens on --package com.shop",
         "recording the screen before every input on emulator-5554: `history` lists them, `evidence ID` shows one; "
         "pictures are not redacted"),
        ("tap-agent record-screens off",
         "stopped recording screens on emulator-5554; the screen the last input led to is recorded too"),
    ],
    "evidence": [
        ("tap-agent evidence 7f3a9c",
         "The screen after a failed command on emulator-5554 (request 41), read 60 ms after it ended\n"
         "picture: .tap/agent/evidence-7f3a9c.jpg read 25 ms after it ended; not redacted\n"
         "\n"
         "# com.shop · window 1\n"
         "  [TextView] \"Card declined\""),
    ],
    "capture": [
        ("tap-agent capture --name checkout-bug",
         "capture checkout-bug saved to .tap/agent/capture-emulator-5554-checkout-bug-20261121-215915-931\n"
         ".tap/agent/capture-…/emulator-5554.screenshot.png\n"
         ".tap/agent/capture-…/emulator-5554.hierarchy.xml\n"
         ".tap/agent/capture-…/emulator-5554.snapshot.txt\n"
         ".tap/agent/capture-…/emulator-5554.device-info.json\n"
         ".tap/agent/capture-…/emulator-5554.logcat.txt\n"
         ".tap/agent/capture-…/emulator-5554.history.txt\n"
         "…"),
        ("tap-agent capture list", "2026-11-21T19:59:18.401Z  checkout-bug  emulator-5554  2.6MiB"),
        ("tap-agent capture clean checkout-bug",
         "cleaned capture checkout-bug (.tap/agent/capture-emulator-5554-checkout-bug-20261121-215915-931)"),
    ],
    "deaths": [
        ("tap-agent deaths", "#1 com.shop crashed (pid 23554): java.lang.IllegalStateException: Out of stock"),
        ("tap-agent deaths --trace 1",
         "com.shop crashed (pid 23554): java.lang.IllegalStateException: Out of stock\n\n"
         "java.lang.IllegalStateException: Out of stock\n"
         "\tat com.shop.Cart.pay(Cart.kt:88)\n"
         "\tat com.shop.CheckoutActivity.onPay(CheckoutActivity.kt:41)"),
    ],
    "media-record": [
        ("tap-agent media-record start --for 20s", "recording started"),
        ("tap-agent media-record stop -o checkout.mp4", "saved recording to checkout.mp4"),
    ],
    "perf": [
        ("tap-agent perf start com.shop --memory-interval 2s --process-interval 500ms",
         "performance capture of com.shop started (frames every 0.5s, memory every 2s, process every 0.5s); "
         "sampling ends by itself after 600s"),
        ("tap-agent perf stop",
         "saved performance capture to .tap/agent/perf-emulator-5554-0d6b1f3a9c2e4b7d8a5f6e1c2b3a4d5e/capture.json\n"
         "com.shop, 14.2s\n"
         "frames  611 (2 flagged, left out) in 1 window  p50 7.9 ms  p90 12.4 ms  p95 15.1 ms  p99 28.6 ms  max 41.3 ms\n"
         "memory  total PSS first 84211 KB, last 91872 KB, peak 92040 KB (7 samples)\n"
         "cpu     average 31.4%, max 88.2% of one core, up to 41 threads (28 samples)\n"
         "clock   device-to-host uncertainty 0.31 ms"),
    ],
    "trace": [
        ("tap-agent trace start --app com.shop --for 30s", "system trace started; perfetto ends it by itself after 30s"),
        ("tap-agent trace stop -o checkout.perfetto-trace",
         "saved system trace to checkout.perfetto-trace (private canonical copy: "
         ".tap/agent/trace-emulator-5554-5f0c2a9e1b7d4c8e9a3f6b2d1e0c7a54/trace.perfetto-trace), 18734211 bytes; open it in https://ui.perfetto.dev"),
    ],
    "heap": [
        ("tap-agent heap com.shop --gc -o shop.hprof",
         "saved heap dump to shop.hprof (private canonical copy: "
         ".tap/agent/heap-emulator-5554-0b4e8d2c7a9f4e1b8c3d5a6f7e2b1c90/heap.hprof), 39123456 bytes of com.shop "
         "(pid 4321, Android hprof); open it in https://ui.perfetto.dev or Android Studio, or convert it with hprof-conv"),
    ],
    "profile": [
        ("tap-agent profile start com.shop --for 30s", "CPU profile of com.shop started; simpleperf ends it by itself after 30s"),
        ("tap-agent profile stop -o feed.perf.data",
         "saved app profile to feed.perf.data (private canonical copy: "
         ".tap/agent/profile-emulator-5554-7d2e9b4c1a6f4e3b8c5d0a9f2e1b6c73/profile.perf.data), 2310456 bytes of com.shop "
         "(simpleperf-perf-data) (simpleperf I cmd_record.cpp:891] Samples recorded: 8121. Samples lost: 0.); "
         "read it with `analyze profile`, simpleperf report or Android Studio"),
    ],
    "analyze": [
        ("tap-agent analyze trace checkout.perfetto-trace --startups --frames com.shop",
         "trace processor  Perfetto v60.0-57f1f64de\n"
         "startup  com.shop cold 512.3 ms (initial display 498.1 ms, full display 903.4 ms)\n"
         "frames  com.shop: 214 frames, 6 janky (App Deadline Missed 5, Buffer Stuffing 1); slowest 48.2 ms"),
        ("tap-agent analyze leaks shop.hprof",
         "1 application leaks, 0 library leaks, 0 unreachable objects; analysed in 3412 ms (API 34)\n"
         "application leak  com.shop.CheckoutActivity received Activity#onDestroy() callback (1 traces, retains 48216 bytes in 812 objects; signature 6f1c...)\n"
         "  ┬───\n"
         "  │ GC Root: System class\n"
         "  ..."),
        ("tap-agent analyze profile feed.perf.data --main-thread --mapping mapping.txt",
         "8121 samples of cpu-clock in com.shop, 0 lost (API 34, simpleperf 1.build.13464643)\n"
         "thread  100.0%  com.shop (4321, main)\n"
         "functions  self, total, function (file)\n"
         "  21.4%  38.0%  com.shop.PriceFormatter.format (/data/app/com.shop/base.apk)\n"
         "  9.7%  9.7%  __memcpy_aarch64_simd (/apex/com.android.runtime/lib64/bionic/libc.so)\n"
         "  ..."),
    ],
    # Acting on elements
    "do": [
        ("tap-agent do 'fill id=card 4242' 'tap id=pay'",
         "1. filled id=card\n"
         "2. tapped id=pay\n"
         "\n"
         "# com.shop · window 1\n"
         '@e6  [TextView]  "Paid. Receipt #4471"'),
        ("tap-agent do --save dark-on --about 'Turns on dark theme' 'app cold-launch com.android.settings' "
         "'tap \"text=Display & touch\"' 'tap \"text=Dark theme\"' 'wait \"text=Dark theme,checked=true\"'", None),
    ],
    "replay": [
        ("tap-agent replay",
         "dark-on  com.android.settings  Turns on dark theme\n"
         "log-in  com.shop  Logs in with the test account · values: user, password (secret)"),
        ("tap-agent replay log-in --value user=ada@example.com",
         "1. cold-launched com.shop\n"
         "...\n"
         "replayed log-in: all 6 steps ran and its check held (wait text=Orders)\n"
         "\n"
         "# com.shop · window 1\n"
         '@e41  [TextView]  "Orders"'),
    ],
    "goal": [
        ("tap-agent goal --app com.android.settings 'Which app is the default browser?'",
         "· tap text=Apps\n"
         '· tap "text=Default apps"\n'
         "· check\n"
         "done: Chrome is the default browser.\n"
         "(2 steps, 3 model replies, 6.6 s)"),
        ("tap-agent goal --app com.android.settings 'Which app is the default browser?'",
         "replaying the saved steps\n"
         "· tap text=Apps\n"
         '· tap "text=Default apps"\n'
         "done: Chrome is the default browser.\n"
         "(saved steps, no model, 2 steps, 3.1 s)"),
    ],
    "tap": [
        ("tap-agent tap @e4 --no-settle", "tapped @e4"),
        ("tap-agent tap id=pay",
         "tapped id=pay\n"
         "# com.shop · window 1\n"
         '+ @e6  [TextView]  "Paid. Receipt #4471"\n'
         "# removed\n"
         '- @e4  [Button]  "PAY $12.40"  id=pay  accepts=tap'),
        ("tap-agent tap id=save --expect toast:saved",
         'tapped id=save\nevents:\n✓ toast "Card saved" (com.shop)'),
        ("tap-agent tap text=Item --long", "long-tapped text=Item"),
    ],
    "fill": [
        ("tap-agent fill id=email me@example.com", "filled id=email"),
        ("tap-agent fill id=card 4111111111111111 --sensitive", "filled id=card"),
    ],
    "type": [
        ("tap-agent type id=email ' extra'", "typed 6 characters"),
        ("tap-agent type 1234", "typed 4 characters"),
    ],
    "clear": [("tap-agent clear id=email", "cleared id=email")],
    "submit": [("tap-agent submit id=search", "submitted id=search")],
    "action": [
        ("tap-agent action @e9", "@e9 offers: expand, focus, 'Archive', 'Mark as read'"),
        ("tap-agent action @e9 expand", "performed expand on @e9"),
        ("tap-agent action @e9 Archive --custom", "performed 'Archive' on @e9"),
    ],
    "progress": [("tap-agent progress id=volume 40", "set progress 40 on id=volume")],
    "keyboard": [("tap-agent keyboard", "keyboard shown"), ("tap-agent keyboard hide", "keyboard hidden")],
    # Gestures
    "scroll": [("tap-agent scroll id=feed down", "scrolled down (finger up) id=feed; more to scroll")],
    "scroll-until": [
        ("tap-agent scroll-until id=feed text~=Receipt", 
         "found text~=Receipt inside id=feed\n"
         "# com.shop · window 1\n"
         '+ @e52  [TextView]  "Receipt #4471"  id=title\n'
         "# removed\n"
         '- @e44  [TextView]  "Today"  id=title'),
    ],
    "swipe": [("tap-agent swipe id=card --finger left", "swiped finger left id=card")],
    "fling": [("tap-agent fling id=feed down", "flung down (finger up) id=feed; at the end")],
    "drag": [("tap-agent drag text=Milk id=basket", "dragged text=Milk onto id=basket")],
    "pinch": [("tap-agent pinch id=map open --percent 60", "pinched open 60% id=map")],
    # Keys, system panels and the display
    "key": [
        ("tap-agent key back", "pressed back"),
        ("tap-agent key volume-up --count 2", "pressed volume-up x2"),
        ("tap-agent key volume-down --duration 2s", "long-pressed volume-down for 2s"),
        ("tap-agent key power --long", "long-pressed power"),
        ("tap-agent key --list", "soft-left  1\nsoft-right  2\nhome  3\nback  4\n…"),
    ],
    "panel": [("tap-agent panel notifications", "opened notifications")],
    "rotate": [("tap-agent rotate landscape", "rotated landscape: display landscape, left (2400x1080)")],
    "screen": [("tap-agent screen", "screen on, keyguard not showing"),
               ("tap-agent screen unlock", "screen on, keyguard not showing")],
    # Apps and permissions
    "app": [
        ("tap-agent app cold-launch com.shop", "cold-launched com.shop (pid 4242)"),
        ("tap-agent app launch com.shop .ui.ItemActivity --extra item:long=42", "launched com.shop"),
        ("tap-agent app grant com.shop android.permission.CAMERA", "granted android.permission.CAMERA to com.shop"),
        ("tap-agent app running com.shop", "com.shop is running"),
        ("tap-agent app launch-times com.shop --timeout 5s",
         "com.shop launch times (oldest first):\nDisplayed .MainActivity +812 ms\nFully drawn .MainActivity +1430 ms"),
    ],
    "permission": [
        ("tap-agent permission",
         "permission dialog (com.android.permissioncontroller) offers: allow-foreground-only, allow-one-time, deny"),
        ("tap-agent permission allow-one-time", "pressed allow-one-time"),
    ],
    # Debuggable app data
    "app-data": [
        ("tap-agent app-data list com.shop databases", 'file 20480 "shop.db"\nfile 8192 "shop.db-wal"'),
        ("tap-agent app-data export-db com.shop shop.db ./shop-db",
         "saved database bundle to ./shop-db (keep database and sidecars together)"),
    ],
    # Device conditions and location
    "condition": [
        ("tap-agent condition",
         "animations on\ndark-mode off\nfont-scale 1\ndensity 420 dpi\nairplane-mode off\nwifi on\n"
         "mobile-data on\nlocale en-US\nstay-awake on\nime-with-hard-keyboard on\nhigh-contrast-text off\n"
         "color-inversion off\nbold-text off"),
        ("tap-agent condition locale --json", '{\n  "locale": [\n    "en-US"\n  ]\n}'),
        ("tap-agent condition dark-mode on", "dark-mode on (restored on release)"),
    ],
    "location": [("tap-agent location 52.37 4.89", "location mocked at 52.37, 4.89 (ends on release)")],
    "wifi": [
        ("tap-agent wifi scan", "Wi-Fi scan requested"),
        ("tap-agent wifi scan --wait --timeout 15s",
         '"Lab Wi-Fi"  wpa2/wpa3  -50 dBm  2437 MHz  02:15:b2:00:00:01  0.3s ago'),
        ("tap-agent wifi list --saved", '"Lab Wi-Fi"  wpa2/wpa3'),
        ("tap-agent wifi connect 'Lab Wi-Fi'", "connected to Wi-Fi 'Lab Wi-Fi'"),
    ],
    # Notifications, toasts and the clipboard
    "notification": [
        ("tap-agent notification",
         "com.shop: 'Order shipped' - 'Arrives Tuesday' [Track, Dismiss]\n"
         "com.android.systemui: 'Virtual SD card' - 'For storing photos, videos, music and more' [Explore, Eject]"),
        ("tap-agent notification open --title 'Order shipped' --button Track", "pressed 'Track' on the notification"),
    ],
    "toast": [
        ("tap-agent toast", "#1 1795275040120 toast 'Card saved' from 'com.shop'\nnext: --after 6793fef1-…:1"),
        ("tap-agent toast saved --wait", "toast 'Card saved' from com.shop"),
    ],
    "clipboard": [("tap-agent clipboard SAVE20", "clipboard set (6 characters)"), ("tap-agent clipboard", "SAVE20")],
    # Files and the gallery
    "push": [("tap-agent push ./fixtures/cart.json /sdcard/Download/cart.json",
              "pushed 2048 bytes to /sdcard/Download/cart.json (removed on release)")],
    "pull": [("tap-agent pull /sdcard/Download/receipt.pdf", ".tap/agent/out/receipt.pdf")],
    "media": [("tap-agent media ./fixtures/receipt.jpg",
               "added /sdcard/Pictures/tap/receipt.jpg to the gallery (removed on release)")],
    "mic": [("tap-agent mic ./fixtures/order-pizza.wav --preset voice-recognition",
             "played 2.40s into the microphone (voice-recognition preset)"),
            ("tap-agent mic start ./fixtures/order-pizza.wav",
             "playing 2.40s into the microphone (mic preset); `mic status` follows it, `mic stop` ends it"),
            ("tap-agent mic stop", "stopped after 1.10s of 2.40s")],
    "listen": [("tap-agent listen start", "listening with playback audio; `listen stop` ends it and saves what was heard"),
               ("tap-agent listen --for 5s -o chime.mp4",
                "heard 5s of playback audio, saved to chime.mp4; peak -6.0 dBFS, average -20.0 dBFS")],
    # Turning a session into a test
    "map": [
        ("tap-agent map",
         "shop · com.example.shop · 14 paths, 212 steps · changed 2026-12-20 (3 days ago)"),
        ('tap-agent map path "Your order" --here',
         "Map shop · com.example.shop 2.3.0 · 12 screens · 14 paths, newest 2026-12-20 (3 days ago)\n"
         "From “Home” to “Your order”, 2 steps:\n"
         "1. on “Home”: Tap “Basket” → “Basket”\n"
         "2. on “Basket”: Type in “Name”, then Tap “Continue” → “Your order”\n"
         "What was typed is not kept: use values of your own.\n"
         "This is how it was done before, and the app may have changed: look at the screen after each step."),
        ("tap-agent map show Basket", ""),
        ("tap-agent map where", ""),
        ("tap-agent map blocked", ""),
        ("tap-agent map save shop",
         "saved 9 new steps of this session: shop · com.example.shop · 15 paths, 221 steps"),
    ],
    "history": [
        ("tap-agent history --last 1m",
         '2026-11-21T19:56:42.242Z  emulator-5554  step 93: fill res("email") me@example.com → succeeded\n'
         '2026-11-21T19:56:51.096Z  emulator-5554  step 97: tap res("pay") settle → succeeded\n'
         "2026-11-21T19:56:51.610Z  emulator-5554  CRASH com.shop (pid 23554): java.lang.IllegalStateException: Out of stock\n"
         '2026-11-21T19:58:56.721Z  emulator-5554  step 98: wait res("receipt") → failed (WAIT_TIMEOUT)'),
        ("tap-agent history mark checkout", "mark emulator-5554 'checkout' at d01dda20-5b45-4b6e-847b-b51d15b486d5:3959"),
        ("tap-agent history keep start checkout", "keeping 'checkout' (devices attached later join it)"),
        ("tap-agent history keep stop checkout", "stopped keeping 'checkout'"),
        ("tap-agent history --kept checkout",
         "kept range checkout (stopped)\n"
         '2026-11-21T19:56:42.242Z  emulator-5554  step 93: fill res("email") me@example.com → succeeded\n'
         "…"),
    ],
    # Device events
    "watch": [
        ("tap-agent watch toast window --for 10s",
         'toast "Card saved" (com.shop)\nwindow state com.shop.ReceiptActivity "Receipt" (com.shop)'),
        ("tap-agent watch --until-first window --package com.shop --timeout 5s",
         'window state com.shop.ReceiptActivity "Receipt" (com.shop)'),
    ],
    # Agent setup
    "mcp": [("tap-agent mcp", ""), ("tap-agent mcp --allow-run", "")],
    "skill": [("tap-agent skill", "---\nname: tap-android\n…")],
}

# verb -> notes shown under the examples. Things the options table cannot say.
NOTES: dict[str, list[str]] = {
    "snapshot": [
        "`accepts=` says what the node takes: `tap`, `long-tap`, `edit`, `scroll`, or `actions` "
        "for other accessibility actions (see `action`).",
        "The keyboard and the status and navigation bars collapse to one header line each; "
        "`--keyboard show` and `--system-bars show` list their nodes, `omit` drops them, and `--window N` "
        "shows one window in full.",
    ],
    "tap": [
        "Prints what the tap changed as soon as the screen can be read: `+` added, `-` removed, or the "
        "whole new screen when it opened one. `--no-settle` returns at once.",
        "A refusal says what to do next, for example `several nodes match; use a ref from snapshot or a "
        "narrower selector`. Nothing is sent to the device.",
    ],
    "wait": [
        "Once the condition holds, prints what changed since the screen was last printed, or the whole new screen. "
        "`--no-settle` leaves it out. When the screen cannot be read then, the wait still succeeds and says so.",
    ],
    "scroll-until": [
        "Prints what changed on the screen, as `wait` does. `--no-settle` leaves it out.",
    ],
    "do": [
        "Each step is a tap-agent command line in one argument, so quote what has spaces inside it: "
        "`'tap \"text=Default apps\"'`.",
        "Stops at the first step that fails, changes nothing on the screen or meets a permission dialog, "
        "and prints which steps did not run.",
        "`--fast` looks at the screen only after the last step, so a step without effect does not stop the rest.",
        "`--save` runs the steps for real and keeps them only when every one ran. A routine starts with "
        "`app cold-launch PACKAGE`, ends with a `wait` and names its targets by selectors, not refs.",
    ],
    "replay": [
        "Acts for real each time: a routine that creates something creates another one.",
        "Stops before an input whose window, target or switch is not as it was when it was saved. Go on from the "
        "screen it prints; a replay from the start would repeat the steps that ran.",
    ],
    "goal": [
        "`codex` needs the Codex CLI 0.179 or newer, signed in with ChatGPT. `claude` needs `pip install 'claude-agent-sdk>=0.2.205,<0.3'` "
        "and `ANTHROPIC_API_KEY` or a cloud provider; a claude.ai subscription is used only with `TAP_GOAL_CLAUDE_LOGIN=1`.",
        "The goal, the screens and any screenshot it takes go to that model.",
        "The steps are kept in the agent directory once the check passes, unless one typed a `--sensitive` text or anything "
        "on a screen with a password field. They run again only on screens that look the same, with every switch in the same position.",
        "Exit code 1 when the goal was not reached; the steps that ran are printed all the same. It never installs apps or clears their data.",
    ],
    "type": ["The target comes first, as for `fill`: `type [TARGET] TEXT`; alone, TEXT goes to the focused field. `fill TARGET TEXT` replaces the field's text instead."],
    "keyboard": ["`hide` sends one Back key only when a keyboard shows, then waits up to 2 s for it to go."],
    "action": ["Click is not an action here: use `tap`. An action the node does not offer is refused before "
               "anything happens."],
    "key": ["As for `tap`: `--long` holds for the device's long-press time, `--duration` for a time you give "
            "(and implies `--long`); `--count N` repeats with `--interval` between presses."],
    "record-screens": ["Off by default: each input waits while its screen is read. The screens live in the server's "
                       "history, under its retention and storage limits; `history keep` keeps them longer, "
                       "`history --save-screens DIR` writes them to files."],
    "evidence": ["Every command that fails and every wait that gives up prints an id here, unless the device was "
                 "attached with `--evidence off`. The server keeps the newest 16 of a session, until it ends, and those of `record-screens` with its history. For the "
                 "screen now, use `snapshot` or `screenshot`."],
    "capture": ["`screenshot` saves only the image and `snapshot` saves nothing; `capture` is the bundle to "
                "attach to a bug. `-o DIR` must be a new directory: nothing is overwritten."],
    "map": [
        "A map needs recorded screens: `record-screens on` before the actions (`tap-explorer run` and "
        "tests with `TAP_SCREENS` record their own). `save` also reads the screen the last input led to.",
        "With one saved map no `--map` is needed. A screen is named by its name in the map, or by words that only it has.",
        "`blocked` lists what a crawl left alone or could not do. What you open and save leaves the list.",
    ],
    "history": [
        "A window that ends now (`--last`, `--last-action`) shows the newest page and ends with "
        "`older: --after POSITION`; `--from`, `--since-marker` and `--step` read forward.",
        "Missing evidence is never silent: a `GAP:` line where capture stopped, or a `WARNING:` line.",
    ],
    "deaths": ["Any step that makes a watched app crash exits with code 4 and prints the crash under its output."],
    "mcp": ["Serves MCP on stdin and stdout until the client disconnects. CLI and MCP share sessions and history."],
    "run": ["Put runner options before the Python file or stdin marker. Use devices directly in a multi-device session, or pass --device to choose a primary.",
            "Script output goes to stdout and stderr, and the run summary goes to stderr."],
}
