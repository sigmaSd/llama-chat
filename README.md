# Llama Chat

**The phone side of [llamatop](https://github.com/sigmaSd/llamatop).** llamatop runs open models on your own PC
with llama.cpp and serves them over your Tailscale network; Llama Chat brings them to your Android phone, built
around Android itself rather than a chat screen alone. Your conversations go from your phone to your PC and
nowhere else (web search, when the model uses it, goes to the search engine).

<p>
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1-chat.png" width="200" alt="A chat with a Markdown table">
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2-tool.png" width="200" alt="An alarm the model proposes, waiting for a tap">
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3-search.png" width="200" alt="An answer from a web search, with its sources">
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/4-ask.png" width="200" alt="Ask Llama Chat over selected text">
</p>

Get it from [GitHub releases](https://github.com/sigmaSd/llama-chat/releases) (F-Droid: submitted). You need
llamatop on a PC: install it, turn on its gateway, and scan its QR codes in the app.

- **Selected text, in any app**: the text-selection menu gets **Ask Llama Chat**. Its sheet offers **Explain**,
  **Translate** and **Rewrite** (and **Summarize** for long text), or any question about the text. Rewrite and
  Translate offer **Replace**, which puts the result in place of the selection when the field is editable.
- **Share to it**: text, links (it reads the page for the model), images, and PDFs (their text on Android 15+,
  else the first pages as images).
- **The assistant**: make it the default digital assistant app and a long-press (home, or the power button,
  depending on the phone) opens it over what you're doing, with the screen's text and a screenshot as context,
  listening at once.
- **Voice**: the mic records on the phone and llamatop's speech model (Cohere Transcribe 2, on the PC's CPU)
  writes it down: `POST /v1/audio/transcriptions` on the same gateway. A pause ends the recording. Pick the
  language in Settings (detection is fine for English, less so for short clips in other languages), or switch
  to the phone's own recognizer. As the assistant, the app is also the phone's default recognizer, so other
  apps that ask Android for speech recognition get llamatop's too.
- **Chat**, kept in a history (the drawer; long-press a chat to delete it): pick a run from the gateway's list, stream answers, see the model's thinking apart from the answer,
  take a photo with the camera or attach images (the run's vision projector reads them).

- **Tools** (in the chat, the share sheet and the assistant): the model can search the web (DuckDuckGo's HTML
  results, no key) and read pages, and do things on the phone: alarm, timer, calendar event, message draft (SMS
  or WhatsApp, looking up a contact's number if you allow contacts), call (opens the dialer), directions, open
  an app, flashlight, copy text, and your approximate location (for prayer times, weather, places nearby;
  Android asks once). Anything that leaves the app or changes the phone shows a card and waits for
  your tap; searching, reading, the flashlight, opening an app and copying run at once. The tools are
  llama-server's OpenAI-style function calls; their list is fixed, so it stays in the prompt cache, and each
  message carries the date and time instead of the system prompt.

Each task has its own small system prompt that never changes between requests (see `Task` in
[Conversation.kt](app/src/main/java/io/github/sigmasd/llamachat/Conversation.kt)); what varies goes in the user's
message. llama-server keeps that prompt in its cache, so the answer starts at once. Thinking is off unless you
turn on **Think** (`chat_template_kwargs: {"enable_thinking": false}`).

## Set up llamatop

In llamatop, Settings → Gateway: turn on **Reachable from your tailnet** and copy the key. The phone must be on
the same tailnet. In the app's Settings, press **Scan QR code** and scan the two codes llamatop shows under
Settings → Gateway → **Show QR codes** (a code starting with `http://` or `https://` fills the address,
anything else the key; it connects once both are set). Or type them: the address looks like
`http://my-pc.tailnet-name.ts.net:9931/v1`; paste the key and press **Save and connect**. Scanning uses
CameraX and ZXing, so it needs no Google Play Services; the camera is asked for only when you press Scan. The address and key are stored encrypted with a key kept in the
Android Keystore.

The gateway refuses requests that carry an `Origin` header (web pages), which is one reason this is a native app.

Other OpenAI-compatible servers (llama-server itself, for one) work for chat, the tools and the rest, given their
address and key; speech to text needs llamatop's `/v1/audio/transcriptions`.

Web search uses DuckDuckGo's plain HTML results by default. To keep searches on your own machines, set your
[SearXNG](https://docs.searxng.org/) instance in Settings → Web search (it needs `json` in `search.formats`).

## Make it the assistant

Settings → **Choose the assistant app** (Android: Settings → Apps → Default apps → Digital assistant app), pick
Llama Chat, and turn on **Use text from screen** and **Use screenshot**. Allow the microphone the first time you
tap the mic.

An assistant app becomes the phone's default speech recognizer too: Llama Chat's records and has llamatop write
it down (or passes requests to the phone's own recognizer, if Settings → Voice says so).

## Build

Needs a JDK (17+) and an Android SDK with platform 37 and build-tools 36. Point `local.properties` at the SDK
(it is not committed):

```properties
sdk.dir=/path/to/android-sdk
```

Build (memory-capped, since Gradle and Kotlin are hungry):

```bash
systemd-run --user --scope -p MemoryMax=6G -p MemorySwapMax=0 ./gradlew assembleDebug
```

Install on a phone with USB debugging (debug builds are `io.github.sigmasd.llamachat.debug`, "Llama Chat Dev",
so they sit beside the release):

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Release builds are signed from the environment (`LLAMA_CHAT_KEYSTORE`, `LLAMA_CHAT_STORE_PASSWORD`,
`LLAMA_CHAT_KEY_ALIAS`, `LLAMA_CHAT_KEY_PASSWORD`); without them `assembleRelease` makes an unsigned APK. F-Droid
builds that unsigned APK from the release tag and checks it against the signed one on GitHub (reproducible
builds), so both carry the same signature. See [RELEASING.md](RELEASING.md).

## Layout

| File | What |
| --- | --- |
| `Settings.kt` | settings, encrypted with an Android Keystore key |
| `Gateway.kt` | `/v1/models`, streaming `/v1/chat/completions` (SSE), page text for shared links |
| `Conversation.kt` | the tasks and their fixed system prompts, messages, streaming state |
| `MainActivity.kt` | chat and settings |
| `QuickActivity.kt` | the sheet over other apps: text selection, share, assistant |
| `Assistant.kt` | `VoiceInteractionService` and its session: screen text and screenshot |
| `Voice.kt`, `Recorder.kt` | dictation (recorded here, written down by llamatop), and the phone's default recognizer |
| `Tools.kt` | the tools: definitions, web search, phone actions |
| `Attach.kt` | images to data URLs, PDFs to text or page images |
| `History.kt` | saved chats (JSON files in the app's private storage) |
| `Ui.kt`, `Markdown.kt` | theme, messages, the composer, the model picker; Markdown rendering |
| `Scanner.kt` | the QR scanner for setup |

Icons are Material icons (Apache 2.0). Later work is in [TODO.md](TODO.md); changes in [CHANGELOG.md](CHANGELOG.md).

## License

GPL-3.0-or-later, like llamatop. See [LICENSE](LICENSE).
