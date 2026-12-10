# Llama Chat

An Android app for your own AI models. It works with any OpenAI-compatible server (llama-server, Ollama,
vLLM or a hosted API), and it is built into Android rather than being a chat screen alone.

To run the models on your own PC, use [llamatop](https://github.com/sigmaSd/llamatop). It serves them over
Tailscale and writes down your speech on the PC. You set the app up by scanning two of its QR codes.

<p>
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1-chat.png" width="200" alt="A chat with a Markdown table">
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2-tool.png" width="200" alt="An alarm the model proposes, waiting for a tap">
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3-search.png" width="200" alt="An answer from a web search, with its sources">
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/4-ask.png" width="200" alt="Ask Llama Chat over selected text">
</p>

Get it from [GitHub releases](https://github.com/sigmaSd/llama-chat/releases). It has also been submitted to F-Droid.

- **Ask Llama Chat** in any app's text-selection menu: explain, translate or rewrite the text, or ask about it.
- **Share** text, links, images and PDFs to it.
- **Assistant**: a long-press opens it over any app, with what's on the screen as context. Also a
  quick-settings tile and a home-screen widget.
- **Voice**: your server writes down what you say as you speak (`/v1/audio/transcriptions`), or the phone does.
- **Web**: the model searches and reads pages, and drives a built-in browser for shops and script-built sites.
- **Phone tools**: alarms, reminders, calendar, messages, maps, music, Do Not Disturb, notifications and your
  location. Actions that change something wait for you to tap.
- **Scheduled tasks**: requests that run by themselves, like a morning brief, answered as a notification.

## Build

You need JDK 17+ and an Android SDK with platform 37. Set `sdk.dir` in `local.properties`, then run:

```bash
systemd-run --user --scope -p MemoryMax=6G -p MemorySwapMax=0 ./gradlew assembleDebug
```

To make a release, see [RELEASING.md](RELEASING.md). Planned work is in [TODO.md](TODO.md).

## License

GPL-3.0-or-later.
