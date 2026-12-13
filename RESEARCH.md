# Research notes: matching the Reply Guy extension on Android

Source studied: **Reply Guy - Free AI Reply Generator v4.1.3** (Chrome MV3 extension): `manifest.json`, `popup.html`, `popup.js`, `contentScript-min.js`, `content.js`, `background.js`.

## 1. What the extension actually does

| Part | Finding |
|---|---|
| `content.js` | Dead demo code ("Custom Tweet Button" alert). Not used for replies. |
| `background.js` | Entirely commented out (old TweetAI key validation). No background logic. |
| `contentScript-min.js` | All the real logic: toolbar injection, tweet reading, prompt, API calls, model fallback, insertion. |
| `popup.js/html` | Settings: provider, model, API key, Smart Model Switching, "About You & Reply Style". Stored in `chrome.storage.sync`. |

### Prompt (copied exactly into `Prompts.kt`)

There is **no system prompt**. A single user message is sent:

```
{tweet}

Reply to the above tweet with a one-line response in a {tone} tone. Don't use quotes at the start or end of your reply.[ Use this replying style: {style}][ Make sure to include: {keyword}]
```

- `{tweet}` = `innerText` of the first `article div[data-testid="tweetText"]` on the page: **post text only**, no author, no thread.
- `{style}` = "About You & Reply Style" (added only if non-empty).
- `{keyword}` = toolbar "Keywords..." box (added only if non-empty).
- No emoji or hashtag rules and no length rule besides "one-line". The "Very Short" tone is the only length control.
- Output post-processing: `trim()` then strip one leading and one trailing `"` or `'` (`/^["']|["']$/g`).
  Janu Reply adds one safe extra step: removing `<think>…</think>` blocks that reasoning models (e.g. Qwen3 on Groq) can emit.

### Tones (toolbar dropdown, same order)

Positive (default, first item) · Sarcasm · Love · Helpful · Question · Very Short · Positive & Question · Praise · Angry · Thank You · Negative / No · Disagree.
The last tone and keyword are remembered (`lastTone`, `lastKeyword`).

### Providers and models

| Provider | Endpoint | Request |
|---|---|---|
| Gemini | `POST https://generativelanguage.googleapis.com/v1beta/{model}:generateContent?key={key}` | `{"contents":[{"parts":[{"text":prompt}]}]}`, default generation settings |
| Groq | `POST https://api.groq.com/openai/v1/chat/completions` | `{"model", "messages":[{"role":"user","content":prompt}], "temperature":0.8}`, Bearer key |
| OpenRouter | `POST https://openrouter.ai/api/v1/chat/completions` | same as Groq, plus `HTTP-Referer: https://x.com` and `X-Title` headers |

Model lists (popup) and Auto chains (content script) are copied verbatim into `Providers.kt`:

- Gemini models: Auto, `models/gemini-flash-lite-latest`, `models/gemini-flash-latest`, `models/gemma-3-27b-it`. Auto chain in that order.
- Groq: 16 models; Auto chain: llama-3.1-8b-instant → llama-3.3-70b-versatile → openai/gpt-oss-20b → openai/gpt-oss-120b → meta-llama/llama-4-scout-17b-16e-instruct → qwen/qwen3-32b → gemma2-9b-it.
- OpenRouter: 6 models; Auto chain: llama-3.3-70b-instruct:free → gemini-2.0-flash-exp:free → qwen-2.5-7b-instruct:free → gpt-4o-mini → gpt-4o.

Defaults: provider **gemini**, model **auto**, Smart Model Switching **on**.

### Fallback logic (copied into `AiClient.generateWithFallback`)

- Model = auto → try the provider chain in order, continue on any error.
- Specific model + smart switching on → try the chosen model first, then the rest of the chain; only continue when the error message contains quota / resource / exhausted / limit / not found / unavailable / decommission / does not exist / model / 429 / 503, otherwise stop.
- Specific model + smart switching off → one call only.
- Error messages shown to the user use the same mapping (API key / blocked / quota / generic).

### Insertion and UI on the web

The toolbar ("Keywords..." input, tone select, "Inspire Reply" button) is injected above `[data-testid="toolBar"]` whenever a button whose text is a "Reply" word (15 languages) is on screen. The reply is inserted with a synthetic `textInput` event into the contenteditable reply box, replacing its content.

## 2. Android design and best practices

**Why an AccessibilityService:** the official X app (`com.twitter.android`) loads no extensions. An AccessibilityService is the only sanctioned way for another app to read its screen and type into its fields without modifying X. An IME (keyboard) is the other sanctioned way to type text.

- **Config:** `canRetrieveWindowContent`, `flagRetrieveInteractiveWindows` (lets us find X's window even while our overlay or the keyboard is focused), `flagReportViewIds`, `flagIncludeNotImportantViews`; events: window state/content changes, focus, clicks. Events are debounced (250 ms) so the tree is scanned at most ~4×/s and only while X is in front.
- **Detecting the reply composer:** an editable node in X's window that is *not* search or DMs (hint/id filters), plus either a "reply" hint ("Post your reply"), a "Replying to …" label or a Reply button whose text matches the extension's 15-language list. New posts don't trigger it, exactly like the extension.
- **Reading the post (getReplyTargetTweet equivalent):** X's composer shows the parent post above the reply box, so we take the longest non-UI text node above the reply EditText (text before content description, UI labels/handles/counters/times filtered). Fallback 1: the post captured when you tapped a Reply button in the timeline or post detail (longest text in that row). Fallback 2: the broadest visible text. The detected post is shown in the expanded bar so you can verify it.
- **Inserting:** `ACTION_FOCUS` → `ACTION_SET_TEXT` with `ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE` (replaces the box content, like the extension), then cursor moved to the end. If X rejects SET_TEXT: copy to clipboard, select all, `ACTION_PASTE`. Setting text fires X's TextWatcher, so the Reply button enables normally.
- **Overlay:** `TYPE_ACCESSIBILITY_OVERLAY` window, so **no SYSTEM_ALERT_WINDOW ("draw over other apps") permission** is needed. `FLAG_NOT_FOCUSABLE` by default so typing stays in X; it becomes focusable only while you type in the Keywords box, then returns.
- **Android 13+ restricted settings:** sideloaded apps can't enable accessibility until "Allow restricted settings" is turned on in App info. Onboarding explains this and links App info.
- **IME fallback:** `InputMethodService` with the same bar; inserts with `performContextMenuAction(selectAll)` + `commitText`; post text comes from the accessibility service, the last captured post, or the clipboard. `switchToPreviousInputMethod()` returns to your normal keyboard.
- **Privacy:** settings in private `SharedPreferences`, `allowBackup=false`, network only to the selected provider, no third-party SDKs.

## 3. Known risks

- X UI changes (labels, layout, ids) can break composer or post detection. The heuristics avoid resource ids where possible and use text and layout position instead.
- OEM battery managers can kill accessibility services.
- Model names marked "latest" or ":free" can be retired by providers. Auto mode and Smart Switching move on to the next model automatically.
