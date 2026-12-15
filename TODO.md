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
- The page pops up full screen when the model looks at it: `browser_screenshot` opens the live view for a
  moment because a WebView off screen draws nothing. Take screenshots on a private VirtualDisplay
  (a Presentation with the WebView, frames from an ImageReader) instead: nothing shows, canvas and 3D still
  draw on the GPU, and scheduled runs can take them too. Check it on the phone.
- `open_page` brings the page up full screen even when the model only checks its own work: a `show` option,
  so it's shown only when the user asked to see it (the step's View page stays).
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
- Several servers: today Settings takes one address and key. Keep a list instead, each added by its QR code
  or typed, and show their models in one picker, each with where it runs ("Qwen4-35B-A3B · pc",
  "Claude · pc"). For acp-chat's gateway (Claude Code, Codex, opencode on the PC's subscriptions, its own server
  on port 9932 beside llamatop's 9931: ../acp-chat/docs/plans/gateway.md), and for a second PC. Once llamatop
  and the gateway let the user's own devices in without a key, a server needs only its address (the phone
  can't list tailnet devices itself: no `tailscale` command on Android).
  For the gateway, each request also sends the chat's id (`x-conversation: Conversation.id`, one line in
  Gateway.kt) so the agent's session follows the chat.
- Gmail: tried on the phone with a real account (Connect, search_email, read_email, a PDF attachment and its
  text, a web search after reading mail waiting for a tap). Not tried yet: draft_email, a scheduled run that
  reads mail, an agent or new_chat carrying the rule on.
- `read_notifications` brings in text anyone can send (SMS, mail previews, chat messages), like email does, but
  web tools don't ask first after it. Decide whether it should count as reading mail.
- Snippets in search_email's list (the start of each mail's text), if the model reads too many mails to find one.
- When the context fills up, the work stops: a 32k model read web pages on prayer time formulas for 9 minutes
  and filled its context before writing anything (2026-12-15). Ideas, smallest first: past about 75% with
  work left, the app tells the model to go on with `new_chat` and a brief (today it's for when the user asks);
  past a few pages read in the main chat, it tells the model to hand the research to an `agent`; and old page
  reads keep only their start as the chat goes on, not only once the server refuses it.
