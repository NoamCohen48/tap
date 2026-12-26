## Evidence

A command that fails, and a wait that gives up, prints an evidence id. `evidence ID` shows the
screen **as it was at that moment**, outline and picture, whatever the app did since: read it
before deciding why a step failed, instead of a `snapshot` of what is there now. It says how long
after the failure each part was read, and why a part is missing (`SECURE_WINDOW`: the app forbids
pictures). Its nodes have no refs; take a new `snapshot` to act. The newest 16 of a session are
kept until it ends. Pictures are not redacted: `attach --no-evidence-image` captures none.

`record-screens on` keeps the screen **every input was made on**, for a flow you want to go through
later: `history` lists them between the steps, `evidence ID` shows one with what the input aimed
at, `history --save-screens DIR` writes a page's to files. The screen an input led to is the one
before the next; `record-screens off` records the last. `--after` adds the screen right after each
input, unsettled unless `--settle 1s`; `--waits` the screen that ended each wait; `--package PKG`
keeps only that app's. Inputs wait for their capture, so leave it off when nobody will look.

`screenshot` saves a PNG and prints its path. Use `--crop-on TARGET` to isolate one selector
or ref, or `--overlay-refs` to draw interactive refs from the paired snapshot. CLI `--json`
adds dimensions and geometry. MCP uses `crop_on` or `overlay_refs` and can return the image
without saving it with `save=false`.

`capture` saves one evidence bundle: screenshot, hierarchy, device info, driver diagnostics and
device logs/crashes, including **current** activity/task/window state, the screen as a
`snapshot.txt` outline with refs, plus the device's history
as `history.txt` (what `history --logs --details` prints) and `history.json` (`tap-history/2`):
the session's steps, calls, crashes, ANRs, gaps and device log, all that is kept or
`--last 10m` / `--from TIME`. A part that fails is listed (`history failed: …`) and the rest are
saved. When something goes wrong and the screen matters, `capture` first: the screen does not
wait. `history --last 30s --logs --details` reads what led up to it at any time.
`capture --name NAME` labels a bundle; its first line names it (`capture NAME saved to DIR`, or
its id). `capture list [-L] [--newer-than 1h | --since TIME]` lists bundles newest first, `capture show NAME|ID` its files,
`capture clean NAME|ID` (or `--older-than 2h`, `--all`) deletes the files the agent saved,
refusing a folder that holds anything else. It creates a new private directory (0700)
and files (0600), refusing existing destinations. Files go under `.tap/agent/` unless `-o`
says otherwise. History keeps timestamped references to the external files,
not their contents. Clean never deletes those files. Index failure preserves saved files and
warns; do not repeat capture to recover them. A history read never collects current state.

`media-record start --for 10s` starts silent video through the daemon's scrcpy.
`media-record stop [-o NEW_FILE]` verifies and saves it privately. Video runs until stopped by
default. Use `--max-size 512` to reduce the long edge from 1024 px, or `--max-size 0` for native
resolution. Start can add sound with `--audio auto|playback|output|mic`: `auto` is `playback` (API
33+, apps can opt out) or `output` below it (API 30+, mutes speakers); `mic` captures the
microphone, or the audio `mic` injects with the default `--preset mic`. `--no-video` records
audio only.
When the daemon host has FFmpeg with libass and libx264 plus `ffprobe`, video
recordings include a short ring at each Tap contact on the default display. The
ring is rendered into the saved video. Without the renderer, the original video
is saved.

To hear what an action causes: `listen start`, act, `listen stop [-o FILE]`; it saves the audio and
prints its peak and average level (-100 dBFS is silence). `listen --for 5s` hears what already
plays. To talk to the app: `mic start FILE.wav [--preset voice-recognition]` returns once apps hear
the file, so act or wait while it plays; `mic status` and `mic stop` follow it, and `mic FILE.wav`
waits until it all played. Use the preset the app records with. `media-record`, `listen` and `mic`
run side by side.

With the scrcpy server JAR configured, start waits for the first video frame and for any
requested audio to initialize. The daemon writes MP4 and shares video with watchers using the
same capture settings. The scrcpy executable can return from start before capture begins.
Stop before detach or release to retrieve the clip. If the daemon cannot write the MP4, stop
reports the failure. Failed start or stop calls are never replayed. Stop retains a private
canonical copy under `.tap/agent/` before an optional custom copy. If the custom copy fails,
use the artifact named in the error. Your test controls app launch, stop, and restoration.
