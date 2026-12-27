# Grok Book Reader

Grok Book Reader is an Android app that reads the current page of any book app, translates it with xAI Grok, and speaks the translation with Grok TTS. The default setup is English books read aloud in Vietnamese.

It works over Kindle, Google Play Books, Moon+ Reader, Libby, PDF readers, browsers, and other Android apps.

## Features

- **Screen reading with ML Kit OCR fallback.** Accessibility text is used when a book app exposes it. If the page text is too thin, the app captures the screen and runs on-device ML Kit OCR.
- **Reading Region selector.** Draw a box over the book text so status bars, headers, page numbers, and footer controls stay out of the capture. The same region is used for Accessibility and OCR.
- **xAI OAuth Device-Code or API Key login.** Sign in with a Grok / xAI account, or paste an API key. Tokens and keys stay on the device.
- **Grok translation and TTS.** Each page is translated into the selected target language and read aloud with a Grok voice.
- **Summarize code and un-speakable blocks.** Code, tables, logs, and similar blocks are summarized in the target language instead of being read verbatim. A block that continues onto later pages is captured first, then summarized once normal prose resumes.
- **Configurable page-turn gestures and early prefetch.** Choose swipe, tap-edge, or scroll page turns. Auto-next can prefetch the next page before the current audio ends, then return to the current page so you can keep reading along before the forward flip.
- **Language-agnostic Book Memory.** Named book profiles keep glossary terms, character names, forms of address, and tone consistent for any source and target language pair. Memory updates in the background and can be turned off for articles or casual browsing. Settings can cap glossary terms per book from 10 to 100 and the injected Book Memory prompt from 1,000 to 5,000 characters.
- **Per-book usage stats.** The Stats tab shows pages read, translation and Book Memory tokens, TTS characters, and estimated API-equivalent cost for each book.
- **Saved pages and offline replay.** Finished translations and TTS audio are stored per book. A matching re-read can play the saved page without another Grok call, and the Books tab can replay saved pages offline.

## What you need

- An Android phone running Android 8.0 (API 26) or newer
- Either a Grok / xAI account for OAuth device-code sign-in, or an xAI API key from [https://console.x.ai](https://console.x.ai)
- The debug APK: `GrokBookReader-debug.apk`

## Install the APK

1. Copy `GrokBookReader-debug.apk` to your phone.
2. Open the file and allow installs from that source if Android asks.
3. Launch **Grok Book Reader**.

## First-time setup

1. Open **Settings** and choose an authentication mode:
   - **Grok OAuth (Device Code)** (default): tap **Sign in with Grok**, copy the code, open the sign-in page, and approve access. Tokens stay on the device and refresh automatically.
   - **API Key**: paste your xAI API key. The key stays on the device.
2. Tap **Test Connection**. The result reports whether auth, translation, and TTS succeeded.
3. Leave the defaults if you want English → Vietnamese:
   - Source language: English
   - Target language: Vietnamese
   - Translation model: `grok-4.20-non-reasoning`
   - Voice: Eve
4. On **Home**, grant:
   - **Display over other apps** so the floating reader bar can appear
   - **Accessibility Service** (`Grok Book Reader`) so the app can read text and turn pages
   - **Screen Capture** for Kindle and other apps that do not expose book text
   - **Notifications** so playback controls stay available
5. Tap **Start Floating Reader**.

## Read a book

1. Open your book app to the page you want.
2. Tap **Read** on the slim floating bar.
3. Grok translates the page and reads it aloud. Use Play/Pause and Stop at any time.
4. Tap the **Transcript** icon to open the translation card. It stays hidden until you ask for it, and it does not open automatically when playback starts or the page turns.
5. Tap **Auto-next** for hands-free reading. When Auto-next is off, **Continue on manual page turn** watches for the next page after the current page finishes and keeps reading, including any unfinished sentence carried over from the previous page. In **Settings → Page Turning**, choose the gesture (swipe, tap edge, or scroll), the settle timeout, and whether to prefetch the next page a few seconds before the current audio ends. **Return to current page after prefetch** turns back after capturing the next page so you can keep reading along, then flips forward when that page starts speaking. The app keeps a short cross-page context so translation and voice stay continuous, strips repeated overlap from scroll captures, and stops if the next capture matches the previous page.
6. Tap **Region** on the floating bar to draw a reading box over the book text. Save it to ignore status bars, headers, page numbers, and footer controls. The same box is used for Accessibility and OCR. **Settings → Reading Region** can enable, redraw, or reset the box. Even without a custom box, standalone page numbers, progress lines, clocks, and short nav labels are skipped.
7. Tap **Minimize** to collapse the bar into a tiny pill against the screen edge. Tap the pill to expand the bar again. Tap **Close** (`×`) to stop playback, clear the session, and dismiss the overlay.
8. Tap the **Book** icon to switch book profiles or turn Book Memory off. An active profile keeps glossary terms, character names, forms of address, and tone consistent across the book for the configured source and target languages. Edit or rename profiles in the **Books** tab. Memory updates in the background while audio plays and survives Stop and app restarts.

Capture mode:

- **Auto**: try Accessibility first, then OCR if the page text is too thin
- **OCR Only**: always screenshot and run on-device text recognition
- **Accessibility Only**: only read text exposed by the current app

## Quick Test

Open the **Quick Test** tab, paste a passage, and tap **Translate & Read** to check your API key, translation, and voice without opening another app.

## Build from source

Requirements: JDK 17 or 21, Android SDK 35.

```bash
./gradlew assembleDebug
./gradlew testDebugUnitTest
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

## Privacy

- The xAI API key and OAuth tokens are stored locally with Android EncryptedSharedPreferences.
- **Sign Out** clears OAuth tokens from this device only.
- Page text is sent to xAI only when you ask the app to translate or speak.
- Screen captures are processed on-device with Google ML Kit and are not saved.
