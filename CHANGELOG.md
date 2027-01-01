# Changelog

## 0.4.33

- Share into a chat: what another app shares opens the app, which asks where it goes: the chat that's open, a new one or
  any other, found by search. It then waits over the message box, to ask about it, pick Summarize, Explain, Translate or
  Key points, or just send. In the wrong chat, open another: it follows.
- Artifacts that take it are on the same screen. The small sheet that opened for shared things is gone; the one for
  selected text and the assistant stays.
- A file shared twice under the same name no longer replaces the first one in its chat.

## 0.4.32

- Artifacts can share: their Share or Export button opens the phone's share menu with text, a link or files
  (`navigator.share`, as on any web page), so a game's data goes to WhatsApp in two taps. Only right after a tap.
- Downloads in artifacts work: a download link asks where to save the file. Nothing happened before.
- Artifacts and skills from the gallery say when there's a newer version: a quiet notification, and an Update button on
  the Artifacts screen. Looked for once a day, only when you have something from it. Nothing updates by itself, and
  Settings → Advanced → Gallery updates turns it off.

## 0.4.31

- Reminders come on time without a setting to turn on: Android 13 and later give the app exact alarms at install. On
  phones that freeze apps in the background (Xiaomi, Samsung, Oppo…), quiet reminders are set as clock alarms too, like
  those that ring; the status bar may show an alarm icon while one waits.
- Lemonade servers: only the models that can chat are listed, no longer those for pictures, video or search. Its
  speech-to-text models work for the mic, and its voices for reading aloud once the server is said to be yours.

## 0.4.30

- Answers read aloud: tap the speaker button under an answer, or turn on Settings → Reading aloud to hear them as
  they're written, sentence by sentence. Code is skipped, and only the chat that's open is read. Another app's sound, the
  mic or leaving the chat stops it.
- The phone's voice reads, or a voice model on your own computer: Kokoro, with llamatop 0.1.33 or llama.cpp's
  llama-server. What it can't read (Kokoro only speaks English) goes to the phone's voice. A cloud server is never used.
- Thanks to piercebondurant, who proposed it and built a first version on their fork.

## 0.4.29

- "Allow all" on notifications, for those who turn it on in Settings → Advanced: when a Termux command waits for your
  OK, its notification can also let that chat run its next commands without asking. Off, only the chat itself offers it,
  as before. Once a chat has read email or notifications, its commands ask again. Proposed by piercebondurant.
- Settings has an Advanced section, for options most people don't need.

## 0.4.28

- Approve or deny a step from its notification, without opening the app: Termux commands, reminders, scheduled tasks,
  deletions, Do Not Disturb. Approve asks to unlock the phone first. What opens another app, needs a permission or has
  more to read still opens the chat.
- Each step that waits has a notification of its own, which opens its chat: with two chats waiting, only one was told.
- Compact long chats earlier: Settings → Long chats has them compacted after an answer, once they take 50 to 90% of the
  model's context. Until you pick one, only when they no longer fit, as before.
- Thanks to piercebondurant, who proposed both and built them first on their fork.

## 0.4.27

- OpenCode's free models are no longer listed: OpenCode answers them only to its own app, so they gave an error here.
  Its other models stay, with a key, and Kilo's free models still need none.

## 0.4.26

- AI providers without a server of your own: Settings → Add an AI provider lists more than 300 (OpenAI, Anthropic,
  Google, OpenRouter, Groq…). Paste your key, and their models join the others. The app talks to them directly.
- Start with nothing to set up: Kilo's free models answer without an account. Their makers may keep what you write, so
  the app says so first.
- "Free only" in the model list, and in the list of providers those with free models.
- On Android 17, the assistant can be given the screen again: "Ask about screen" was missing, as Android now wants an
  assistant to declare that it uses it. Thanks to piercebondurant for finding out where it went wrong.
- An answer cut at the model's length limit no longer runs the half-written action it ends with. The model tries again
  with less, and after three times the app stops and says so.
- A scheduled task for local models only stays so when the model changes it, and never runs on a cloud one.
- An artifact that's told a model is local gets the local one, also when a cloud server has one of the same name.
- Android closing the process of the app's web pages no longer closes the app.
- The licenses of the code the providers need are in Settings, under About.

## 0.4.25

- Restoring a backup whose file is cut short (a copy that didn't finish, say) could delete what's on the phone before it
  failed. Now the whole file is read and checked first, and nothing changes on the phone until that's done. If putting
  it in place fails, everything goes back as it was.
- A cut backup says so, and what's readable in it can be added.
- Back up now and the daily backup check the file they wrote. One that Android stopped halfway is deleted at the next
  start, and the app says so.
- Chats that a failed restore left on the phone without listing them are listed again.

## 0.4.24

- What an artifact asks the AI is answered even if you leave the app or the screen turns off, like a chat's answer.
  Closing the artifact still stops it.

## 0.4.23

- The model tests its own pages in the background: a test runs out of sight, and the model goes on by itself when it ends,
  with the app off screen too. It replaces waiting a guessed number of seconds.
- The browser no longer comes up on your screen when the model looks at a page, and it can look while you're elsewhere.
- What an agent, or a Termux command of up to 15 minutes, came to also reaches the model with the app off screen.
- A message you send mid-answer, or work that ends then, no longer looks to Claude Code, Codex or opencode like an
  interruption. This needs Llama Chat desktop 0.2.2, or acp-chat 0.7.5, on the computer.
- Stop also stops Claude Code or Codex while it waits for a tool or for your tap: it could go on by itself later.
- The phone doesn't sleep in the middle of an answer, unless it waits for your tap.
- A page the model only checks says "Check", with View page. Open page is for pages meant for you.
- A page shown inside another page gets its answers from `llamachat.ask`, `llamachat.model` and the like.
- The model is no longer told that a page's icon is missing.

## 0.4.22

- Settings → Tools says how many tokens each tool takes at the start of every chat, and what they come to for local and
  cloud models.
- Cloud only: keep a big tool for cloud models, so that local ones have less to read before their first answer.

## 0.4.21

- Notifications are guarded like email: once a chat has read them, what it sends to the web waits for your tap, so a
  message from someone else can't have the model pass on a login code. It can be turned off in Settings → Tools, under
  Read notifications. A scheduled task can't use the web after reading them, unless you turn this off.
- When a card waits for your tap below what you see, the ↓ says "Needs your OK".
- A connection lost in the middle of an answer is said in words.
- The app says that a web search goes to Bing when DuckDuckGo gives nothing.

## 0.4.20

- The model keeps its own thinking from one step to the next: when it uses tools, it goes on from what it worked out
  before each step, where it used to see only the calls and their results. Once the chat fills half of the context, the
  thinking of older steps is left out to make room. A server that refuses it is asked again without it.

## 0.4.19

- Compact a long chat: type `/compact`, or tap the ring at the top. The model goes on from a summary of the older
  messages, which you can still read, and you can undo it. A chat that no longer fits is compacted by itself instead of
  failing.
- Show all: a long message of yours, and what each step was given and gave, open whole over the screen.
- Agents can use Termux, once you've turned it on: their commands wait for your tap on the agent's card, one by one or
  all of that agent's at once.
- Code in an answer has its own copy button, so you copy a command without the text around it.
- Long files: the model reads them by line, and a search shows the lines around each match, so it finds its place in one
  step. A long text or PDF you share no longer fills the chat: its start goes in, and the model reads the rest from the
  file. PDFs are no longer cut at 60,000 characters.
- Artifacts can reach your devices: `llamachat.fetch` lets a page talk to a TV, a lamp or anything else with an http://
  address on your network, which a browser refuses. It asks you about each one, whoever made the page.
- On Android 17, a model server on your own network can be reached again: the app asks for the new local network
  permission when a server or a device needs it, and says what to allow when it was refused.
- Voice: with a speech model on your own server (llamatop), your words show as you say them, the last ones paler while
  they may still change.
- Voice: what you say right after tapping the mic is no longer lost when you tap stop, and the recording doesn't end
  while you're still talking. The last word is heard to its end, and if nothing was heard, the app says so.
- Fixed: the thinking of some small models showed in chat titles, with a `</think>`.

## 0.4.18

- Skills in the gallery: publish one of yours from Skills, or install one someone else wrote. Your model gets a copy
  ready without what is only yours, and you read it over before you send it. An installed skill works like any other,
  with all your tools, so the app shows you all of its text first.
- Use a skill once: ask for one from the gallery ("use the tea-timer skill from the gallery"), or tap Use once where you'd
  install it. It works in that chat only, and goes with it.
- The first one there: [install-shizuku](https://sigmasd.github.io/llama-chat-artifacts/s/install-shizuku/). It sets up
  Shizuku with Termux, so your model can run Android's own shell commands, as over adb but with no computer.

## 0.4.17

- Each chat remembers the model it was used with, and goes on with it when you open it again. A new chat starts with the
  one you picked last.

## 0.4.16

- Share to an artifact: a photo, a text, a link or a file from another app goes straight to an artifact that takes it.
  Pick it under "Open in" when you share to Llama Chat, or in Android's share menu when the phone shows it there. Ask
  your model to let one of yours receive shares.
- Work in the background: the model can start a long Termux command or an agent and go on talking to you. What came of
  it goes back to the model when it's done, or when you open the chat again.
- Say which model does it: "have opus research this", "every morning, with qwen and no thinking". It works for agents,
  new chats, scheduled tasks and pages (`llamachat.ask`), with how hard it thinks.
- A lost connection to llamatop is noticed, and the answer is asked for again instead of hanging (it needs the next
  version of llamatop).
- When your PC can't be reached because Tailscale is off, a button connects it.
- The built-in browser zooms, on sites that forbid it too. Web addresses in messages open with a tap, and so do
  pictures, to see them whole and zoom in.
- The model's wait has a Skip button. The house of a local model is colored. An open artifact changes to its new version
  when the model saves one.
- You're asked to let the app run in the background only when something you set up needs it.
- Fixed: a crash when a message to a cloud model was held back for your OK. Changes you made to a message like "Publish …"
  or a skill's didn't reach the model. Artifacts from the gallery couldn't download from Hugging Face.

## 0.4.15

- Termux: the model can run commands in the Termux app, a Linux terminal on your phone: nmap, python, git, ssh. Off until
  you turn it on in Settings → Tools, which walks you through the setup. You see each command before it runs, or say
  yes to all of a chat's. Agents, scheduled tasks and artifacts can't use it, and it can't reach your chats.
- Publishing an artifact: people can try it on the gallery's website. Your model proposes whether it opens there with
  the data it made up for the pictures, empty, or not at all. You read that data over and change the choice on the
  publish screen. (What a page keeps in IndexedDB isn't taken.)
- Ping: the model can ping a computer, a router or a site, and a page it makes can too (`llamachat.ping`), for a live
  graph. An artifact from someone else asks once for each address. Settings → Tools turns it off.

## 0.4.14

- The artifacts gallery, https://sigmasd.github.io/llama-chat-artifacts/: small apps people made with their models.
  Install one from its page, from Artifacts → Browse the gallery, or by asking your model what's there: it shows
  the ones it suggests with an Install button. The app says who made it and which websites it can contact, and asks
  you. Then it can go on your home screen, and be updated from its menu.
- Publish an artifact of yours (its menu → Publish in the gallery). Your model works in a clean copy without your
  data: it writes the description and takes screenshots with made-up data. You go over the text, pictures and files,
  then send the .zip in an issue on GitHub, where it's checked and read before it's published.
- Artifacts from someone else, from the gallery or a shared .zip, are limited: they see only their own files, contact
  only the websites you agreed to, and ask before they use your model or a tool. The artifact's menu → Limits shows
  this and changes it. Those installed before this version stay as they were until they're updated.
- An artifact stops when you leave it, so it doesn't go on playing or working behind your back. A switch in its
  menu lets one run in the background.
- A long answer isn't cut short after a set number of tools any more: after 100 steps it pauses and asks whether to
  go on, with its tools. A model that repeats the same call with the same result is told so.

## 0.4.13

- Each model says where it runs, local or cloud: a house or a cloud on the model button, and a tag in the
  model list. Llama Chat works it out (llamatop, llama-server, Ollama, vLLM or SGLang at a private address is
  local, acp-chat's agents and anything it doesn't know are cloud), and each server in Settings has a Local
  switch to correct it.
- Settings → Tools lists every tool: turn one off, or mark it "Local only" so cloud models never get it.
  Nothing is marked at first.
- A chat that ran on a local model asks before it goes to a cloud one: nothing is sent until you choose to send
  it or to stay on a local model.
- Export a chat (long-press it in the list): as text, or as a Llama Chat file with everything in it, which opens
  in Llama Chat again when shared to it.
- Artifacts can use the camera. It asks you first, as the microphone does. File buttons in pages work too: they
  open the phone's picker, or the camera app when the page wants a photo.
- `llamachat.ask` takes pictures (`{images: [...]}`: files, canvases, images, addresses) and `{local: true}` for a
  local model only. `llamachat.model()` says which model would answer, for the page to show.
- Agents and scheduled tasks can be kept to local models too.
- Settings → Model: which model answers pages, and which one answers when only a local model may.
- Local models are told that private things are fine to work with, and not to put them in searches or forms.

## 0.4.12

- Pages the model makes can lock with your fingerprint: `llamachat.unlock(reason)` shows Android's own prompt
  (the fingerprint, or the phone's screen lock) and says whether you passed. It only checks it's you: it
  doesn't encrypt anything. Llama Chat now asks for the USE_BIOMETRIC permission for it, which Android grants
  at install.
- Backups every day instead of every week, keeping the last 7. Once you have a few chats or an artifact, a new
  chat asks once for a backup folder ("Not now" doesn't ask again). A fresh install shows "Had Llama Chat
  before? Restore from a backup" more clearly.
- While a long chat is read, the answer shows how far: "Reading the chat… 40%" (llama-server). The phone also
  waits up to 15 minutes for the first word instead of 3, since llamatop answers one request at a time.
- A file being written shows its name and size as it grows, instead of a bare "Write".
- The model rereads files less: the newest version of a file it wrote stays in its view, reading a file it
  already sees unchanged gets a short "Unchanged" answer, and an edit shows the lines it changed.
- The browser's numbers keep counting from page to page, and a link's number from a page read before still
  opens it, so the model clicks instead of guessing addresses. Reddit pages are read whole again.
- A model template listing its efforts as a map (Muse Glimmer) shows them all in the Thinking menu.

## 0.4.11

- The chat holds still while an answer is written: sending goes down to your message once, and the answer grows
  below it without moving what you read. A ↓ over the bottom of the chat shows while there's more below, and
  takes you to the end. In the assistant too.
- The keyboard gets out of the way: sending puts it away, and so does dragging the chat with a finger.

## 0.4.10

- Settings shows the model in use as one row; tapping it opens the same picker as the chat, grouped by server.
  The list of every server's models grew too long there.

## 0.4.9

- Backup and restore, in Settings → Backup. Back up now saves everything you made in one .zip, wherever you
  choose: artifacts and what they saved, chats, files, skills, reminders, scheduled tasks and settings. Server
  keys and the email password stay out: you enter them again after a restore. The file isn't encrypted.
- Back up every week: into a folder you choose, about once a week, keeping the last 4.
- Restore… shows what a backup holds, then Replace (this phone ends up like the backup) or Add missing (what's
  here stays, what's only in the backup is added). Llama Chat restarts and sets its reminders again. An empty
  first chat offers "Restore from a backup", for a new phone.
- A reinstall with "Keep app data" now gets its settings back too, without their secrets: Android deletes the
  key that encrypted them when the app is uninstalled. Xiaomi's own uninstall dialog doesn't offer to keep the
  data; Android's does.

## 0.4.8

- Uninstalling Llama Chat asks whether to keep its data. Kept, a reinstall brings back your artifacts, chats,
  files, skills, reminders and settings. Before, uninstalling deleted all of it. Nothing is backed up anywhere
  else: the data stays on the phone.

## 0.4.7

- Share an artifact: Share in its menu on the Artifacts screen sends it as a .zip, to share into Llama Chat on
  another phone or to keep. It lists its files to choose from. The ones its page wrote (your data, a water
  tracker's history) start unticked, and what it keeps elsewhere never goes: its own storage, reminders, wake
  and the tools it may use.
- Share that .zip into a chat and say "install it": the model saves it with the same name, icon and color. If
  you already have one by that name, it asks whether this updates yours, as a new version that keeps its data,
  home-screen icon, wake and reminders, or goes beside it.
- `save_artifact` can update one of your artifacts from another folder, and an artifact named by several is
  asked for by its id instead of the first one being picked.

## 0.4.6

- Several chats at once: opening another chat no longer stops the one answering. It goes on (its title is
  still asked for) and closes once done; opened again meanwhile, it's the same chat, not a copy from its file.
  The drawer shows a spinner by each chat still answering, the menu button a dot when one other than the open
  chat is.
- When other chats answer on the same server, the chat says so above the box: a local model shares one
  computer, so each answer is slower until the others finish. Agents through acp-chat aren't counted.
- The drawer's five links (Reminders, Artifacts, Skills, Files, Settings) are one row of icons with their
  names, so the chats get the drawer's height.
- Llama Chat Dev (debug builds) has a hollow bubble icon, unlike the release one even with themed icons.
- Store description: where to download the desktop app.

## 0.4.5

- Artifacts from any chat: an `artifacts` tool lists the user's artifacts and opens one to change it (the
  version in use put back in its folder, its data kept), so "improve my prayer times app" works in a chat, not
  only from the artifact's Change button. Saving it again makes its next version. The desktop app has it too.
- While an answer is still coming, a spinner stays under it, with what the agent is doing when the server says
  (acp-chat 0.7.3's gateway: "Write page…", "Read src/app.ts…"). Before, once an answer had some text,
  nothing showed that Claude was still writing a long page.
- README and store description: how to start with llamatop, or with Claude Code, Codex or opencode through the
  desktop app.

## 0.4.4

- Several servers: Settings keeps a list (added by QR code or typed, each with its key), and the picker lists
  every server's models with the server's name ("Qwen4-35B-A3B · pc"). A chat goes to its model's server; a
  server that can't be reached leaves the others' models listed. An old single server reads as a list of one.
- One Thinking button beside the model, offering only what the model really does: its levels, and Off only if
  it can stop thinking. It shows a bulb, and the level once chosen ("X-high"); the model's name shortens to
  make room. Models are named as the desktop app names them.
- Chats renamed, pinned and arranged by dragging in the drawer, stored as the desktop app stores them.
- Requests say which chat they belong to, so Claude Code, Codex and opencode through acp-chat's gateway keep one
  session per chat.
- Fixes: the model's browser could stay blank and its screenshots fail ("the page didn't come on screen") while
  a quick sheet was left in the background; Stop ends the model's tool calls; a chat deleted while it answered
  stays deleted; the tool calls end after 25 rounds; a chat's title comes from the model that answered.

## 0.4.3

- Artifacts that wake by themselves: a page can ask once to run on a schedule (every Sunday at 01:00, say),
  hidden, to plan its own reminders. A prayer times page gets the coming days' times and sets them, and
  never runs out. While hidden it can only use its files, its own reminders and notifications. Its menu on
  the Artifacts screen has a switch to turn the wake off, Run now, and its last runs with what each one did.
  A wake missed while the phone was off runs as soon as Llama Chat starts again.
- A page sets and replaces its own reminders without a tap (`llamachat.reminders`): they show as one group
  with the page's name, open the page when tapped, and go away when the page is deleted.
- The model is told to take times from an API when there's one (prayer times from AlAdhan), keep its last
  answer for when there's no internet, and plan about 10 days ahead.

## 0.4.2

- Full screen for artifacts: a switch in an artifact's menu on the Artifacts screen hides the status bar and
  the navigation buttons while it's open. A swipe from the edge shows them for a moment. Handy for a game,
  together with Android's app pinning to keep a child in it.

## 0.4.1

- Reminders that ring: each reminder in a batch can ring like an alarm or show quietly, so a wake-up and a
  quiet note can be set together. Before, one setting covered the whole batch, and reminders meant to ring
  could end up silent. The card says how many ring.
- `delete_reminders` removes a group of reminders, or the ones from a date on, after your tap. The model
  changes reminders by deleting and setting them again.
- When reminders might come late (alarms not allowed, no full screen, the app stopped in the background),
  the card says so, with a button that opens the right setting.
- `set_alarm` is only for an alarm you ask for in the Clock app, since the model can't remove one afterward.
  Wake-ups and prayer times go through reminders that ring.
- You can write while the model works. Your message waits above the box, where you can edit or remove it,
  and the model reads it at its next step. Stop puts it back in the box.
- The assistant opens a new chat each time. Holding the power button while Llama Chat or its sheet is in
  front starts the mic in its message box.
- The model's pages and artifacts can speak (`speechSynthesis`, with the phone's voices), and artifacts can
  use the microphone after asking you.
- Links in a reply open in the app's browser.
- `read_page` can keep only some keys of a JSON page.
- The model can no longer wipe a file by writing back the note that stands in for its content.

## 0.4.0

- Gmail: add your account in Settings, under Email, with an app password from your Google account. The model
  searches your mail with Gmail's own search (`from:`, `after:`, `has:attachment`…), reads a mail, and saves
  an attachment to its files, with a PDF's text beside it. It only reads: nothing is sent, deleted, moved or
  marked as read.
- Anyone can write you an email, and a mail can try to give the model orders. So once a chat has read email,
  web searches, pages and the model's own pages wait for your tap, and the card shows what goes out. That also
  holds for the chat's agents and for a chat it continues in. A scheduled run that read email skips them.
- `read_contacts` looks up your contacts by name, number, email or company, or by birthday month, with
  their numbers, emails, birthday, address, company and notes. It asks for the contacts permission the first
  time.
- The assistant keeps its chat: a long-press within 10 minutes of the last one goes on with it, so you can
  ask a follow-up. An answer still being written when you close the sheet keeps going. The pencil button
  starts a new chat.
- `draft_email` opens your email app with a mail written out, to contacts by name too, for you to send.

## 0.3.8

- New screenshots that show more of what it does: browsing a shop, phone actions waiting for your tap, an
  app the model made setting reminders, reminders and scheduled tasks, and skills. The app itself is the same as
  0.3.7.

## 0.3.7

- When the model checks a page, it's told about the notifications the page sent and the tools it left for
  you to confirm, which only happen in the artifact. Before, it saw nothing happen and asked to read your
  notifications to check.
- The model checks its own pages out of sight, so testing one no longer takes over your screen. The step's
  card opens it, and the model brings it up when you ask to see it (`open_page` with `show`). A page you
  open yourself sends its notifications for real.

## 0.3.6

- Artifacts can use the model's tools: `llamachat.tool(name, args)` sets reminders and alarms, reads the
  calendar, searches the web, and so on. What needs your OK in a chat asks in the artifact too, with "Don't
  ask again" for that page, and the Artifacts screen lists what each page may do without asking.
- `llamachat.notify(title, text)` shows a notification from a page, which opens it. The web's
  `Notification` works too: Android's WebView doesn't have one, so a page's notifications used to do nothing.

## 0.3.5

- Share any file to Llama Chat, not only text, images and PDFs. Other files are kept with the chat they're
  shared into, and a .zip is unpacked, so the model can read what's inside. Deleting the chat deletes them,
  and so does closing a share sheet you didn't keep.
- Share a skill's .zip and say "this is a skill, import it": the model adds it after you tap Add skill
  (`install_skill`, which also takes a skill the model downloaded or wrote).

## 0.3.4

- Skills: ask the model to make something a skill ("make this a skill") and it writes the steps, with every
  choice you made, to `skills/<name>/SKILL.md` (the same format as Claude's skills). It sees each skill's name
  and description and reads the rest when a request fits, so "morning brief" or "set up my Fajr reminders"
  is enough, with no questions. A Skills screen in the menu shows them, opens one to read or change it,
  exports it as a .zip to share or move to another phone, and imports one.
- Run a skill yourself: type `/` in the message box and pick one (`/tea-timer make it 6 minutes`), or tap Run
  on the Skills screen. "Only when I run it" keeps the model from starting a skill by itself (Claude Code's
  `disable-model-invocation`), for skills that do a lot at once.
- Voice language: long-press the mic to change it, from a sheet with each language in its own name. The mic
  shows the one it listens for (AR, FR). It now works for the phone's recognizer too, not only the server's
  speech model.
- The calendar can be read for any days, past or future ("what did I have last month"), not only the week
  ahead. All-day events show on the right day west of UTC. Calendars whose sync is off on the phone are
  named, so the model says why their events are missing.

## 0.3.3

- "Go on in a new chat": when a chat gets long, ask the model to continue in a new one. It writes a brief of
  the goal, what was decided and what's left, and the new chat opens from it in place of the old one, which
  stays in the history.
- Long chats keep room: once a chat takes half the model's context, older tool results (pages, searches,
  files) are cut to their start, with a note on what to call again, and older screenshots are dropped. The
  last three results stay whole.

## 0.3.2

- A calculator for the model: it runs a short JavaScript (no web, no files, stopped after 5 seconds) to
  work out sums, dates and lists of times exactly instead of in its head.
- Your own instructions, in Settings, go on top of the system prompt in chats, the assistant and scheduled
  tasks ("I live in Tunis. Answer in Tunisian Arabic."). Settings also shows the system prompt, read only,
  and roughly how many tokens each takes.
- The model looks at what you set up before (your notes, scheduled tasks and reminders) before asking you or
  searching: "remind me to take my medicine after Fajr" uses the Fajr times in your notes.
- "Every day" reminders keep going: the model sets them to the month's end and has a monthly task set the
  next month's.
- The model can change a scheduled task instead of only adding or deleting one.
- Reminders like medicine are plain notifications: only waking up and prayer times ring, and the clock's
  alarms are for waking up.
- The model knows it can read an API's data (JSON) directly, without a browser.
- Listing the files works when the model asks for "." or "/".

## 0.3.1

- The keyboard no longer pops up by itself when you come back to the app, which moved the screen under your
  finger: the message box lets go when the keyboard closes.
- Pages in the browser follow the phone's dark mode, as artifacts do.

## 0.3.0

- The model sees what went wrong on the pages it writes (script errors, files that didn't load) when it
  opens them, so it can fix them.
- The assistant, Ask Llama Chat and share sheets float at the bottom like the phone's assistant, without a
  title bar, with a button that opens the app (with the chat). The assistant sends the screen only after
  "Ask about screen". Copying shows a tick.
- A dot on the model chip says whether the server answers (checked each time the app shows); when it can't
  be reached, the message box says why, and a tap tries again.
- While an answer waits for its first word, it says what for: the model starting, then the chat being read.
- Artifacts: the model saves a small app it made (save_artifact) to use again. It opens full screen with its
  own storage, can go on the home screen, can ask the model (`llamachat.ask`), and keeps its last versions.
  "Change with Llama Chat" starts a chat that changes it. An example comes with the app: Flashcards, whose
  cards your model writes on any topic. Artifacts follow the phone's light or dark mode.
- Stop works at once, also while a model starts. A stopped answer no longer leaves a half-written tool
  call that made the next message fail ("Failed to parse tool call arguments as JSON").

## 0.2.0

- Web pages: the main text without menus, read in parts; a built-in browser the model drives (search boxes,
  clicks, screenshots) for script-built pages and sites behind a browser check, with a live view; `open_url`.
- A browser button in the top bar, with an address field for an address or a search.
- Searches go on in the browser when DuckDuckGo asks for a captcha; long research always ends in an answer.
- Agents: the model can hand a long task (research across many pages) to an agent with a context of its own, which reports back; its steps show under its card.
- Answers keep going when you leave the app, and a notification says when one waits for your OK.
- Scheduled tasks, answered as notifications, and reminders. Run now runs in the app; a run Android stops is tried again, and a time missed earlier today runs when the app next can. The model can list scheduled tasks and delete one (you confirm). Scheduled tasks can run once a month. One reminder card can set many reminders (a month of prayer times); reminders set together show as one group (by the label the model gives the batch, or a text that repeats), so the others stay in sight.
- Reminders can ring like an alarm until dismissed, full screen over the lock screen, with a 5-minute snooze. They're set as clock alarms, which phones deliver on time; the Reminders screen points to the battery setting that lets scheduled tasks run in the background.
- Files the model keeps between chats and scheduled runs: notes, data, and web pages it writes (a chart, a
  checklist, a small app) and opens on your screen. Pages can keep their own data in the files. A Files
  screen lists them; the old notes moved there.
- A page's screenshot shows on its step, so "the screenshot above" is something you can see; chat titles
  name the topic instead of describing the answer.
- Edit any message you sent: the chat goes back to it and goes on from your new version.
- "Open" a site shows it on your screen in one step; each step's View page opens the page of that step.
- In the browser, icon links show where they go and icon buttons their name, and the model is told to click
  links rather than guess addresses.
- The Thinking switch is remembered for each model.
- Pages sized to the screen (canvas games, 3D scenes) show in the app's browser; they were blank.
- Tools for the calendar, notifications, music and Do Not Disturb.
- Dictation shows the text as you speak.
- The camera and photos in the sheet; a quick-settings tile and a home-screen widget.
- A blue theme, like the app's icon.
- Search the chat history; chats are named by the model; a warning before the context runs out.
- PDF text on Android 14 and older.

## 0.1.1

- Set up for any OpenAI-compatible server, not only llamatop. The API key can be empty, and servers that
  refuse `chat_template_kwargs` (such as OpenAI's own API) get the request again without it.
- Setup and About no longer link to llamatop.

## 0.1.0

First release.

- Chat with history, Markdown, the model's thinking shown apart, photos from the camera, and a context gauge.
- **Ask Llama Chat** in the text-selection menu: Explain, Translate, Rewrite (with Replace), Summarize, or a question.
- Share target for text, links, images and PDFs.
- Digital assistant with the screen's text and a screenshot as context.
- Voice written down by llamatop's speech model (or the phone's recognizer).
- Tools: web search (DuckDuckGo or SearXNG), page reading, alarm, timer, calendar event, message draft, dialer,
  maps, open app, flashlight, copy, approximate location. Phone actions wait for a tap.
- Setup by scanning llamatop's QR codes.
