# Changelog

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
