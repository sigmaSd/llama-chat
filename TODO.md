# TODO

## Next milestones

- **Speech to text on the PC** instead of Google's recognizer: Cohere Transcribe 2 through llamatop's gateway
  (`POST /v1/audio/transcriptions`, asked of the llamatop session). The app then records 16 kHz WAV, uploads
  it, and the assistant's recognizer passes requests there too.

- **Camera in the assistant sheet** (the chat has it): take a photo and ask about it, without leaving the app
  you're in.
- **More tools**: reminders without a calendar (a notification at a time), music controls (media session),
  Do Not Disturb (needs its own permission), reading the latest notifications; a private search backend
  (SearXNG on the PC) if DuckDuckGo's HTML page starts refusing.
- **Notification summaries**: a `NotificationListenerService` (the user grants notification access) that
  summarizes what came in, on demand or as one digest notification.

## Smaller

- Search the chat history; name chats with the model (now: the first request).
- Warn before a prompt that won't fit the run's context (`meta.n_ctx` from `/v1/models`).
- Better page text for shared links (readability-style extraction instead of stripping tags).
- PDFs on Android 14 and older are read as images of their first 4 pages: extract text there too
  (`androidx.pdf`, or a small PDF text library).
- A quick-settings tile and a home-screen widget that open the assistant sheet.
- Release signing and a release build.
