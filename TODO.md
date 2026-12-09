# TODO

## Next milestones

- **Camera**: take a photo from the chat and the assistant sheet and ask about it (no file in the gallery).
- **Confirmed phone actions**: the model proposes, the user confirms with one tap, the app does it through
  Android's own intents: calendar event (`ACTION_INSERT` on `CalendarContract.Events`), timer
  (`AlarmClock.ACTION_SET_TIMER`), reminder / alarm (`AlarmClock.ACTION_SET_ALARM`), message draft
  (`ACTION_SENDTO` `smsto:`, or share to the messaging app), directions (`geo:` / `google.navigation:`). Ask for
  a small JSON block in a fixed tool prompt; never act without the tap.
- **Notification summaries**: a `NotificationListenerService` (the user grants notification access) that
  summarizes what came in, on demand or as one digest notification.

## Smaller

- Render Markdown in answers (lists, code, bold).
- Keep chats across restarts (a list of past chats).
- Show the shared image / screenshot as a thumbnail in the user's message.
- Warn before a prompt that won't fit the run's context (`meta.n_ctx` from `/v1/models`).
- Better page text for shared links (readability-style extraction instead of stripping tags).
- PDFs on Android 14 and older are read as images of their first 4 pages: extract text there too
  (`androidx.pdf`, or a small PDF text library).
- A quick-settings tile and a home-screen widget that open the assistant sheet.
- Release signing and a release build.
