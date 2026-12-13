<p align="center">
  <img src="docs/icon.png" width="112" alt="Janu Reply icon" />
</p>

<h1 align="center">Janu Reply</h1>

<p align="center">
  <b>AI replies inside the official X app for Android.</b><br/>
  Open a reply, tap <b>Generate</b>, then tap <b>Reply</b>. That's it.
</p>

<p align="center">
  <a href="https://github.com/Jannat188219/janu-reply-keyboard/actions/workflows/build.yml"><img src="https://github.com/Jannat188219/janu-reply-keyboard/actions/workflows/build.yml/badge.svg" alt="Build APK" /></a>
  <a href="https://github.com/Jannat188219/janu-reply-keyboard/releases/latest"><img src="https://img.shields.io/github/v/release/Jannat188219/janu-reply-keyboard?label=download&color=1DA1F2" alt="Latest release" /></a>
  <img src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white" alt="Android 8.0+" />
  <img src="https://img.shields.io/badge/Kotlin-1.9-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin" />
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-blue" alt="MIT License" /></a>
</p>

---

Janu Reply brings the "Reply Guy" style reply generator from the desktop browser to your phone. A small floating bar appears on top of X's reply box. It reads the post you are replying to, writes a one-line reply in the tone you pick, and puts it straight into the reply box. You stay in control: tap **Reply** on X to post it, or **Regenerate** for another take.

## Features

- **Works inside the official X app** (`com.twitter.android`). No modded X app, no browser needed.
- **Floating bar on the reply box:** Tone ▾ · Generate / Regenerate · Insert. Drag it anywhere; it remembers the spot.
- **12 tones:** Positive, Sarcasm, Love, Helpful, Question, Very Short, Positive & Question, Praise, Angry, Thank You, Negative / No, Disagree.
- **Keywords box** to make sure a word, ticker or @handle appears in the reply.
- **About You & Reply Style** so replies sound like you.
- **3 providers, bring your own key:** Google Gemini, Groq and OpenRouter, with "Auto" model selection and **Smart Model Switching** (falls back to the next model on quota or rate limits).
- **Keyboard fallback:** an optional "Janu Reply Keyboard" with the same Generate bar, in case accessibility insertion ever fails.
- **Lightweight:** under 1 MB, zero third-party libraries.

## How it works

```mermaid
flowchart LR
    A[Open a reply in the X app] --> B[Floating bar appears]
    B --> C[Pick tone, tap Generate]
    C --> D[Post text + tone + your style<br/>sent to your AI provider]
    D --> E[Reply typed into X's reply box]
    E --> F{Happy?}
    F -- yes --> G[Tap Reply on X]
    F -- no --> C
```

## Install

1. On your phone, open the [latest release](https://github.com/Jannat188219/janu-reply-keyboard/releases/latest) and download **JanuReply-v1.0.0.apk**.
2. Open the file and allow "Install unknown apps" for your browser or file manager when Android asks.
3. Open **Janu Reply**.

## Setup (2 minutes)

1. **Turn on the floating bar:** tap **Open Accessibility settings** → *Installed apps / Downloaded apps* → **Janu Reply** → turn it on.
   - *Android 13 or newer:* if the switch is greyed out ("Restricted setting"), go back to Janu Reply, tap **Open App info**, tap **⋮** in the top-right corner → **Allow restricted settings**, then turn it on again.
2. **Pick a provider** (Gemini, Groq or OpenRouter), keep the model on **Auto (Suitable)**, and paste your API key. The help button opens the page where you can create a free key.
3. Optionally write a line in **About You & Reply Style** and choose a default tone.
4. Tap **Save Settings**, then use **Test Generate** to check your key.
5. *(Optional)* Enable **Janu Reply Keyboard** as a fallback.

## Use it

1. In the X app, tap **Reply** on any post.
2. The Janu Reply bar appears. Pick a tone (tap **Positive ▾**), add keywords via **▾** if you like.
3. Tap **Generate**. The reply appears in X's reply box.
4. Tap **Reply** on X to post, or **Regenerate** for a new one. **✕** hides the bar for that reply.

## Supported providers

| Provider | Get a key | Auto chain (tried in order) |
|---|---|---|
| Google Gemini | [aistudio.google.com/app/apikey](https://aistudio.google.com/app/apikey) | gemini-flash-lite-latest → gemini-flash-latest → gemma-3-27b-it |
| Groq | [console.groq.com/keys](https://console.groq.com/keys) | llama-3.1-8b-instant → llama-3.3-70b-versatile → gpt-oss-20b → gpt-oss-120b → llama-4-scout → qwen3-32b → gemma2-9b-it |
| OpenRouter | [openrouter.ai/keys](https://openrouter.ai/keys) | llama-3.3-70b-instruct:free → gemini-2.0-flash-exp:free → qwen-2.5-7b-instruct:free → gpt-4o-mini → gpt-4o |

You can also pin a specific model in settings.

## Privacy

- Your API key is stored **only on your phone** (private app storage) and is sent only to the provider you picked.
- The app only looks at the X app's screen. When you tap Generate, just the post text, your chosen tone, your style note and keywords go to your AI provider. Nothing is sent anywhere else: no analytics, no tracking, no servers of ours.
- The accessibility permission is used only to read the post you're replying to and to type the reply into X's reply box.

## Known limitations

- X changes its app often. If an update changes the reply screen, post detection can break until Janu Reply is updated. Opening the reply from the post itself (not from notifications) gives the best results.
- Some manufacturers (Xiaomi, Oppo, Vivo, Samsung battery saver) may stop accessibility services in the background. Exclude Janu Reply from battery optimisation if the bar stops appearing.
- Free API keys have rate limits. Smart Model Switching helps, but very fast use can still hit quotas.

## Build from source

Requirements: JDK 17 and the Android SDK (platform 34).

```bash
git clone https://github.com/Jannat188219/janu-reply-keyboard.git
cd janu-reply-keyboard
./gradlew assembleRelease
# APK: app/build/outputs/apk/release/app-release.apk
```

Every push is built by GitHub Actions. Pushing a `v*` tag publishes a GitHub Release with the signed APK. Release signing uses the repository secrets `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` and `KEY_PASSWORD`; without them the build falls back to a debug key.

## Project structure

```
app/src/main/java/com/janu/reply/
├── MainActivity.kt              # setup + settings screen
├── ReplyAccessibilityService.kt # detects X's reply box, reads the post, inserts the reply
├── OverlayController.kt         # floating Generate / Regenerate / Insert bar
├── ReplyKeyboardService.kt      # optional keyboard fallback
├── Prompts.kt                   # prompt + tones (same as the Reply Guy extension)
├── Providers.kt                 # providers, models, auto chains
├── AiClient.kt                  # Gemini / Groq / OpenRouter calls + smart switching
├── AppSettings.kt               # on-device settings
└── Ui.kt                        # shared styling
```

See [RESEARCH.md](RESEARCH.md) for how the reply logic was matched to the Reply Guy browser extension.

## Credits

Prompt and tone behaviour follow the free "Reply Guy - Free AI Reply Generator" browser extension (v4.1.3), so results feel the same on mobile. Janu Reply is an independent app and is not affiliated with X Corp.

## License

[MIT](LICENSE) © 2026 Jannat188219
