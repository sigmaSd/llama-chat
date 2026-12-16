# Llama Chat

An Android app for your own AI models. It works with any OpenAI-compatible server (llama-server, Ollama,
vLLM or a hosted API), and it is built into Android rather than being a chat screen alone.

To run the models on your own PC, use [llamatop](https://github.com/sigmaSd/llamatop). It serves them over
Tailscale and writes down your speech on the PC, with Cohere Transcribe running locally. You set the app up by scanning two of its QR codes.

<p>
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1-chat.png" width="200" alt="An answer with a table, from pages the model read">
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2-browse.png" width="200" alt="The model searches a shop with the built-in browser and sorts by price">
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3-actions.png" width="200" alt="An alarm, a week of reminders and Do Not Disturb, each waiting for a tap">
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/4-ask.png" width="200" alt="Ask Llama Chat about text selected in another app">
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/5-artifact-tools.png" width="200" alt="A medicine app the model made asks to set a week of reminders">
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/6-artifact.png" width="200" alt="A water tracker artifact, full screen">
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/7-reminders.png" width="200" alt="Reminders and a morning brief that runs every day">
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/8-skills.png" width="200" alt="Typing / lists the skills">
</p>

Get it from [GitHub releases](https://github.com/sigmaSd/llama-chat/releases). It has also been submitted to F-Droid. Website: [sigmasd.github.io/llama-chat](https://sigmasd.github.io/llama-chat/).

- **Ask Llama Chat** in any app's text-selection menu: explain, translate or rewrite the text, or ask about it.
- **Share** text, links, images, PDFs or any file to it. Share a skill's .zip and ask the model to import it.
- **Assistant**: a long-press opens it over any app, with what's on the screen as context. Another
  long-press within 10 minutes goes on with the same chat. Also a
  quick-settings tile and a home-screen widget.
- **Voice**: your server writes down what you say as you speak (`/v1/audio/transcriptions`; llamatop runs Cohere
  Transcribe on your PC, so your voice doesn't leave it), or the phone does.
- **Gmail**: the model searches and reads your mail and saves attachments (read only, with an app password),
  and drafts emails for you to send. Once a chat has read email, what it sends to the web waits for your tap.
- **Web**: the model searches and reads pages, and drives a built-in browser for shops and script-built sites.
- **Phone tools**: alarms, reminders, calendar, contacts, messages, maps, music, Do Not Disturb, notifications and your
  location. Actions that change something wait for you to tap.
- **Files and pages**: the model keeps notes between chats and writes web pages (a chart, a checklist, a
  small app) that it opens on your screen.
- **Artifacts**: a small app the model made can be kept. It opens full screen, can go on your home screen,
  keeps its data, can ask your model things, and can use its tools (reminders, notifications, the calendar…).
  It can also wake by itself on a schedule to plan its own reminders, like prayer times for the week ahead.
- **Scheduled tasks**: requests that run by themselves, like a morning brief, answered as a notification.
  Reminders can ring like an alarm.
- **Skills**: ask the model to make something a skill, and it can do it again from one sentence, or when you
  type `/` and pick it. Export a skill as a .zip to move it to another phone or share it.

On a computer, the desktop app (early: the same chats, notes, skills, pages, scheduled tasks and voice, plus
Claude Code, Codex or opencode run from the computer) is in [desktop/](desktop/).

## Build

You need JDK 17+ and an Android SDK with platform 37. Set `sdk.dir` in `local.properties`, then run:

```bash
systemd-run --user --scope -p MemoryMax=6G -p MemorySwapMax=0 ./gradlew assembleDebug
```

The desktop app needs Node 24 and [Vite+](https://viteplus.dev): in `desktop/`, `vp install`, then
`vp run install-app` builds it and installs it for your user (`vp run dist` builds the .rpm and .deb too).

To make a release, see [RELEASING.md](RELEASING.md). Planned work is in [TODO.md](TODO.md).

## License

GPL-3.0-or-later.
