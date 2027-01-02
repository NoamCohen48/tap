# Ask Tap design

Ask Tap is used by voice, on top of other apps. Opening the app shows settings; there is no chat.

Three directions were drawn on 2027-01-01: Quiet, Poster and Tiles. Open
[`ask-tap-design/index.html`](ask-tap-design/index.html) to see all screens of each.

**Quiet was chosen.** It is near-black with thin lines and one white accent, set in Geist, in both system
themes. It covers the least of the app Tap is working in.

Decisions that hold for the code:

- **The card is at the top while Tap listens, asks or answers.** It takes touches then, and nothing is
  sent to an app meanwhile.
- **While Tap works, a bubble near the top shows the step and takes no touches.** The driver refuses a
  tap under a window that takes touches (`OBSCURED`), and Android drops touches that pass through an
  opaque window of another app. So the bubble is as see-through as Android asks for. The design drew a
  label in the status bar here, which was too easy to miss.
- **A conversation lasts from "Hey Tap" to "Bye Tap".** Tap listens while it thinks and acts, and words that
  arrive while the model thinks start that step over, since nothing was done yet. It does not listen while
  it talks: Android's recognizer opens the microphone itself, so Tap's own voice cannot be taken out.
- **One driver runs for the whole conversation,** and is installed when Hey Tap is turned on. Installing it
  took most of a minute on a real phone, and was shown as thinking.
- **The screen is read with the driver's dump, without waiting for idle.** Reading it element by element
  waited for quiet each time and never finished on a screen that keeps moving. Selectors for input are
  still resolved by the driver, one match at a time.
- **The wake word runs in the app.** Android offers the low-power detector only to the chosen assistant and
  for enrolled phrases. The microphone closes while the phone is locked, and silence is not recognized.
- **Questions are spoken, and the same answers are shown as buttons** for when talking is not possible.
- **Allowed apps store "all" with its exceptions.** Turning one app off keeps the rest, and apps installed
  later are included.
- **Speech runs through Android, or through the bundled English model.** Sign in with ChatGPT does not cover
  [transcription](https://developers.openai.com/siwc/token-sharing-open-source/preview-limitations), and
  the alternatives are billed per request.
- **A provider is one class.** `ModelProvider` has the account, the models and the conversations; the agent
  loop, the tools and the screens know only that. A conversation stays in the provider's own format, because
  services want their own reasoning and signatures sent back.
- **A custom provider is an address and a key,** and speaks chat completions, which most servers have.
  `http` works only within the person's own network. Several calls in one answer count as the first one,
  because not every server can be told to send one.
- **Claude and Gemini are listed as unavailable.** Neither lets another app sign in with a plan:
  [Anthropic](https://code.claude.com/docs/en/legal-and-compliance),
  [Google](https://geminicli.com/docs/resources/tos-privacy/).
