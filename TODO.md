# TODO

Everything planned for 0.2.0 is in. What's left came up while building it:

- Test the PDF text reader (Android 14 and older) on such a phone, with real-world PDFs; the unit tests
  cover Chromium, LaTeX and LibreOffice output.
- Scheduled tasks can't get a fresh location in the background (that needs the background location
  permission); they use the last one found, up to a day old.
- The browser's live view: back and forward buttons, and a way to hand a page from it to the chat.
- A database the model can query, if files (JSON, CSV) get too big to read in parts.
- Find out why Android cancelled a scheduled run 10 seconds in (job history said "canceled", nothing in the
  app cancels it); a stopped run now retries, but the cause is unknown.
- Pictures of a page are taken out of sight since 0.4.23 (a Presentation on a private VirtualDisplay): check on a
  phone that canvas and 3D pages come out too. Scheduled runs could take them as well.
- An "Allow syncing" button on the calendar step when `read_calendar` names a calendar whose sync is off:
  set its `sync_events` and `visible` to 1 (apps with calendar access may) and `ContentResolver.requestSync`
  its account, then say its events show in a minute or two. Google Calendar's own Sync switch can show on
  while Android has it off: cab-zahrouni did (2026-12-12), and only setting those two values over adb and a
  Sync now brought its 173 events in.
- `llamachat.calendar(from, to)` for the model's pages: read only, the same list `read_calendar` gives, with
  the user's OK the first time a page uses it. Asked for a page that lists each month's money transfers from
  the calendar as they are (2026-12-12); today pages reach only their files and `ask`, so the model can only
  copy what it read once into the page.
- The model added up money from calendar events in its head and the user didn't trust it: tell it in the
  system prompt to use `calculate` for any total, or not to total at all unless asked.
- Several servers, on the phone: both apps keep a list of servers now (Settings; QR codes or typed on Android,
  typed on the desktop), with all their models in one picker as "Qwen4-35B-A3B · pc", each request sent to its
  model's server, and old settings read as a list of one. The desktop was tried with two fake servers; Android
  only compiles and its settings parsing has unit tests. Try it on the phone: an upgrade keeping the old
  server, llamatop (9931) and acp-chat's gateway (9932) added by QR code, a chat on each, the dot and the error
  line when one PC is off. Once llamatop and the gateway let the user's own devices in without a key, a server
  needs only its address (the phone can't list tailnet devices itself: no `tailscale` command on Android).
- Gmail: tried on the phone with a real account (Connect, search_email, read_email, a PDF attachment and its
  text, a web search after reading mail waiting for a tap). Not tried yet: draft_email, a scheduled run that
  reads mail, an agent or new_chat carrying the rule on.
- **Shorter tool descriptions** (2026-12-27): a new chat sends about 9,300 tokens before the first word (46 tools
  8,495, instructions 821). Settings → Tools now shows each tool's size and can keep one for cloud models (0.4.22).
  Next, for every model: the guide to what a page's scripts can do (most of `write_file`'s 1,318), the gallery
  (`artifacts`, `install_skill`) and publishing (`publish_artifact`, `publish_skill`) become built-in skills, read
  when needed, with one small tool behind them for the cards; shorten `schedule_task`, `remind` and `agent`. About
  6,000 in all. Everyday tools stay real ones: the server guides their arguments, which a generic dispatcher loses
  (Astra's review). Compare old and new on some 30 requests with the real models first.
- Calendar invites are text anyone can send too, like notifications; left unguarded on purpose (2026-12-26), as
  a scheduled morning brief needs both the calendar and the web.
- Snippets in search_email's list (the start of each mail's text), if the model reads too many mails to find one.
- Desktop app (desktop/, built 2026-12-15): installed on the PC with `vp run install-app`. Since 2026-12-16 it
  has what Android has but the phone's own tools: chat search, files and notes, skills, scheduled tasks and
  reminders (while the app is open: it quits with its window, so a tray icon that keeps it running would let
  them come with the window closed), pages and artifacts (a page can't be woken on a schedule yet), voice
  through the server's speech-to-text model, the context kept in check, and cloud models kept from the files.
  Released under desktop-v tags (CI on three systems, notes, updates in the window); Windows, macOS, .rpm and
  .deb packages are untested. Since 2026-12-22 each chat has its own browser tabs, and other AIs ask its models with
  `llama-chat ask` (0.2.0). Not tried yet there: a real
  "Sign in with Google" in the browser's tabs, and `llama-chat ask` from the packages on Windows and macOS. The agents come from acp-chat 0.7.0's gateway.
  Not tried yet: the phone using the agents shared from the desktop. Missing next to Android: `new_chat`
  and `agent`. The browser the model drives (browse, click, type, screenshot) is there since 2026-12-19.
- When the context fills up, the work stops: a 32k model read web pages on prayer time formulas for 9 minutes
  and filled its context before writing anything (2026-12-15). Ideas, smallest first: past about 75% with
  work left, the app tells the model to go on with `new_chat` and a brief (today it's for when the user asks);
  past a few pages read in the main chat, it tells the model to hand the research to an `agent`; and old page
  reads keep only their start as the chat goes on, not only once the server refuses it.
- A call mode, as in localGPT (github.com/yazinsai/localgpt, `src/lib/callMachine.ts`, `vad.ts`): listen,
  answer, speak, then listen again, hands-free, with a tap to interrupt the reply. Its end of speech is 1.9 s
  of quiet, "loud" measured against the room's quietest level of the last 3 s, so it works next to a fan or in
  a car. The reply is read out as it streams (the phone's voice, or a server's `/v1/audio/speech`), and a
  foreground service keeps the mic on with the screen off. Its other engine, speech to speech, sends audio
  straight to an audio model over llama.cpp's `/v1/realtime` (LFM3-Audio). Noted 2026-12-16.
- Pictures: a `generate_image` tool for a ComfyUI server in the servers list, as localGPT does (`src/lib/comfy.ts`):
  Z-Image Turbo, 8 steps, square, portrait or landscape. The model writes the prompt, progress comes over
  ComfyUI's `/ws`, the picture from `/view`, and a photo can be edited (Flux 2 Klein). Only worth it with
  ComfyUI running; on the 7600 XT it would be slow. Noted 2026-12-16.
- Not tried on a phone yet (2027-01-01): a download from an artifact (Save as), and the notification for a gallery update.
- Try 0.4.31's reminders on the phone (2026-12-31, only tested on the PC): a quiet one 20 minutes ahead, with battery
  optimization on and the phone locked. A version for Google Play needs the other alarm permission (AndroidManifest.xml).
- Try 0.4.14 on the phone (2026-12-22, only tested on the PC): install from the gallery by asking the model and from
  its website, add to the home screen, Prayer times from the gallery loading its times (its limits, in the phone's
  own WebView), a game going quiet once closed, and updating an app already in the gallery.
- Try publishing with made-up data on the phone (branch publish-try, 2026-12-22, only compiled and unit-tested): that
  the publish screen shows what the clean copy's page kept (Publish.pageStorage reads its localStorage from an empty
  page at the same address), and that the .zip has llamachat-sample.json.
- Announce the artifacts gallery (r/LocalLLaMA, say), once that's tried: it needs other people's apps.
- Desktop app and the gallery: install from it, limits for artifacts from someone else, and publishing.
- A phone shell for the model through Shizuku (github.com/RikkaApps/Shizuku), which gives apps adb's access without a
  PC: other apps' logs, battery use, why Android stopped a task, calendar sync. It runs outside the app, so it can't
  read the chats or files, unlike a shell of our own, which would see little of Android and all of ours. Rules
  agreed on 2026-12-22: off until turned on in Settings → Tools; every command shown whole and waiting for a tap, no
  "always allow"; never for artifacts, agents or scheduled tasks; once a chat ran one, what reaches the web asks
  first, as after email. The user installs Shizuku and starts it through wireless debugging, again after each restart.
  Termux (Python, git, ssh; it takes commands from other apps once allowed) could come later.
- A model on the phone itself, so the app works with no internet: left for now, the models that fit a phone are too
  weak (looked up on 2026-12-23, nothing run). On Luxand's tool-calling tests Gemma 4 E2B gets 51%, E4B 54%,
  Qwen3.5 4B 67% (2.7 GB), and E2B wants a phone with 8 GB of RAM. Look again when a model of about 3 GB is clearly
  better, first with OlliteRT (github.com/NightMean/OlliteRT, server `http://127.0.0.1:8000/v1`). Built in, it would
  be llama.cpp from source, as Agora does on F-Droid (Google's LiteRT-LM is faster, but its GPU part was prebuilt
  only), the model an optional download, with a short set of tools.
