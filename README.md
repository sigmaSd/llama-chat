# Llama Chat

An Android app for your own AI models. It works with any OpenAI-compatible server (llama-server, Ollama,
vLLM or a hosted API) and with AI providers directly, and it is built into Android rather than being a chat screen alone.

It talks to models on your own PC over [Tailscale](https://tailscale.com): local models through
[llamatop](https://github.com/sigmaSd/llamatop), or Claude Code, Codex and opencode on your own subscription
through the Llama Chat desktop app.

**New in 0.4.26: no server needed.** Pick an AI provider in Settings (OpenAI, Anthropic, Google, OpenRouter and more than
300 others) and paste your key, or try Kilo's free models with no account at all.

**The [skills gallery](https://sigmasd.github.io/llama-chat-artifacts/skills/)** has skills people wrote for their
models. [install-shizuku](https://sigmasd.github.io/llama-chat-artifacts/s/install-shizuku/) gives yours Android's own
shell through Shizuku and Termux: what adb can do, with no computer and no root.

**The [artifacts gallery](https://sigmasd.github.io/llama-chat-artifacts/)** has small apps people made with their
models. Ask yours "what can I install from the gallery?", or publish an app of your own.

All changes: [CHANGELOG.md](CHANGELOG.md).

<p>
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/0-termux.png" width="200" alt="The model scans the Wi-Fi with nmap in Termux, and asks before the next command">
<a href="https://sigmasd.github.io/llama-chat-artifacts/"><img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1-gallery.png" width="200" alt="The artifacts gallery: small apps to install"></a>
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1-install.png" width="200" alt="Installing an app from the gallery: who made it and what it can reach">
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1-chat.png" width="200" alt="An answer with a table, from pages the model read">
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2-browse.png" width="200" alt="The model searches a shop with the built-in browser and sorts by price">
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3-actions.png" width="200" alt="An alarm, a week of reminders and Do Not Disturb, each waiting for a tap">
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/4-ask.png" width="200" alt="Ask Llama Chat about text selected in another app">
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/5-artifact-tools.png" width="200" alt="A medicine app the model made asks to set a week of reminders">
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/6-artifact.png" width="200" alt="A water tracker artifact, full screen">
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/7-reminders.png" width="200" alt="Reminders and a morning brief that runs every day">
<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/8-skills.png" width="200" alt="Typing / lists the skills">
</p>

Get it from [GitHub releases](https://github.com/sigmaSd/llama-chat/releases). F-Droid has accepted it too: it will be on [its page](https://f-droid.org/packages/io.github.sigmasd.llamachat/) once they have built it. Website: [sigmasd.github.io/llama-chat](https://sigmasd.github.io/llama-chat/). Apps to install in it: [the gallery](https://sigmasd.github.io/llama-chat-artifacts/).

## Getting started

Put the phone and your PC on the same Tailscale network, then pick what answers you:

- **Models on your PC**: install [llamatop](https://github.com/sigmaSd/llamatop) on the PC and load a model.
  In llamatop, turn on **Settings → Gateway → Reachable from your tailnet**. In Llama Chat, **Settings →
  Servers → Scan QR code**, once for the address and once for the key llamatop shows. It also writes down what
  you say, on the PC.
- **Claude Code, Codex or opencode**: install one on the PC and sign in, as in a terminal. Install the Llama
  Chat [desktop app](https://github.com/sigmaSd/llama-chat/releases?q=desktop), and turn on **Settings →
  Agents** and **Share them with my devices on my tailnet**. In Llama Chat on the phone, add the server
  `http://<your PC's name>:9932/v1`. Keep the desktop app open while you use them.
- **An AI provider**: **Settings → Add an AI provider**, then its key. Kilo needs none for its free models, whose makers
  may keep what you write.
- **Any other server** (llama-server, Ollama, vLLM, a hosted API): type its address and key in Settings.

Each server's models show up in the same picker, so one chat can use Claude and the next a local model.

## Features

- **Ask Llama Chat** in any app's text-selection menu: explain, translate or rewrite the text, or ask about it.
- **Share** text, links, images, PDFs or any file to it, into the chat you're in, a new one or
  an older one, or straight to an artifact that takes it. Share a skill's .zip and ask the model to import it.
- **Assistant**: a long-press opens it over any app, with what's on the screen as context. Another
  long-press within 10 minutes goes on with the same chat. Also a
  quick-settings tile and a home-screen widget.
- **Voice**: your server writes down what you say as you speak (`/v1/audio/transcriptions`; llamatop runs Cohere
  Transcribe on your PC, so your voice doesn't leave it), or the phone does. Answers can be read aloud, by the phone's
  voice or one on your PC (`/v1/audio/speech`).
- **Gmail**: the model searches and reads your mail and saves attachments (read only, with an app password),
  and drafts emails for you to send. Once a chat has read email or notifications, what it sends to the web
  waits for your tap.
- **Web**: the model searches and reads pages, and drives a built-in browser for shops and script-built sites.
- **Phone tools**: alarms, reminders, calendar, contacts, messages, maps, music, Do Not Disturb, notifications and your
  location. Actions that change something wait for you to tap.
- **Terminal**: the model runs commands in the Termux app, a Linux terminal kept apart from your chats. Off until you
  turn it on in Settings → Tools. You OK each command, or all of a chat's or an agent's. Long ones can go on in the background.
- **Local and cloud**: each model says where it runs. Turn any tool off, or keep it for local or cloud
  models only. A chat that ran on a local model asks you before it goes to a cloud one.
- **Files and pages**: the model keeps notes between chats and writes web pages (a chart, a checklist, a
  small app) that it opens on your screen.
- **Artifacts**: a small app the model made can be kept. It opens full screen, can go on your home screen,
  keeps its data, can ask your model things (with pictures), and can use its tools (reminders, notifications, the
  calendar…) and, once you allow it, the camera and the microphone.
  It can also wake by itself on a schedule to plan its own reminders, like prayer times for the week ahead.
- **[Artifacts gallery](https://sigmasd.github.io/llama-chat-artifacts/)**: install apps other people made. They see
  only their own files, and ask before they use a website, your model or your phone. To publish yours, the model
  writes the description and takes screenshots with made-up data, and you check it all before you send it.
- **Skills**: what your model should do for one kind of request, written once and run with `/name`. Take others from the
  [gallery](https://sigmasd.github.io/llama-chat-artifacts/skills/), and read them first: a skill runs with all your tools.
- **Scheduled tasks**: requests that run by themselves, like a morning brief, answered as a notification.
  Reminders can ring like an alarm.
- **Backup**: everything you made in one file, now or every day, restored on a new phone. One chat can be exported
  too, as text or as a file Llama Chat opens again.
- **Skills**: ask the model to make something a skill, and it can do it again from one sentence, or when you
  type `/` and pick it. Export a skill as a .zip to move it to another phone or share it.

On a computer, the desktop app (early: the same chats, notes, skills, pages, scheduled tasks and voice, plus
Claude Code, Codex or opencode run from the computer) is in [desktop/](desktop/). Other AIs and scripts can ask its
models with `llama-chat ask --model opus "…"`, once you allow it in Settings → Other AIs.

## Build

You need JDK 17+ and an Android SDK with platform 37. Set `sdk.dir` in `local.properties`, then run:

```bash
systemd-run --user --scope -p MemoryMax=6G -p MemorySwapMax=0 ./gradlew assembleDebug
```

The desktop app needs Node 24 and [Vite+](https://viteplus.dev): in `desktop/`, `vp install`, then
`vp run install-app` builds it and installs it for your user (`vp run dist` builds the .rpm and .deb too).

To make a release, see [RELEASING.md](RELEASING.md). Planned work is in [TODO.md](TODO.md).

## License

GPL-3.0-or-later. Llama Chat is free software: you can redistribute it and/or modify it under the terms of the GNU
General Public License as published by the Free Software Foundation, either [version 3](LICENSE) of the License, or (at
your option) any later version.
