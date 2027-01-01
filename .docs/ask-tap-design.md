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
- **Questions are spoken, and the same answers are shown as buttons** for when talking is not possible.
- **Allowed apps store "all" with its exceptions.** Turning one app off keeps the rest, and apps installed
  later are included.
- **Speech runs through Android, or through the bundled English model.** Sign in with ChatGPT does not cover
  [transcription](https://developers.openai.com/siwc/token-sharing-open-source/preview-limitations), and
  the alternatives are billed per request.
- **Claude and Gemini are listed as unavailable.** Anthropic
  [does not let other apps use a Claude plan](https://code.claude.com/docs/en/legal-and-compliance). Gemini
  has not been looked into.
