# TODO

Everything planned for 0.2.0 is in. What's left came up while building it:

- Test the PDF text reader (Android 14 and older) on such a phone, with real-world PDFs; the unit tests
  cover Chromium, LaTeX and LibreOffice output.
- Scheduled tasks can't get a fresh location in the background (that needs the background location
  permission); they use the last one found, up to a day old.
- The browser's live view: back and forward buttons, and a way to hand a page from it to the chat.
- A database the model can query, if files (JSON, CSV) get too big to read in parts.
- Try a model-made page after the server is back: open_page showing it by itself, and edit_file.
- Find out why Android cancelled a scheduled run 10 seconds in (job history said "canceled", nothing in the
  app cancels it); a stopped run now retries, but the cause is unknown.
