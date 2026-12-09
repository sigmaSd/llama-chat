# TODO

## Next milestones

- **Scheduled AI tasks** (0.2.0, after the F-Droid submission): prompts that run by themselves at set times
  ("every morning: the weather and my calendar", "Friday evening: summarize the week's news on X"), with the
  tools, the answer arriving as a notification that opens the chat. WorkManager for the schedule; phone
  actions stay confirm-only, so a scheduled run can't do them unasked.
- **Live dictation**: words appear only once you stop (the recording goes up whole); send it in pieces while
  you speak for text as you go.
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
