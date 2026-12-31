# Grok Book Reader

Grok Book Reader is an Android app that reads the current page of any book app, translates it with xAI Grok, and speaks the translation with Grok TTS. The default setup is English books read aloud in Vietnamese.

It works over Kindle, Google Play Books, Moon+ Reader, Libby, PDF readers, browsers, and other Android apps.

## Download

Get the latest APK from the [Latest Release](https://github.com/daltonnyx/grok-book-reader/releases/latest) page. Under **Assets**, download the `.apk` file (for example `GrokBookReader-debug-v17.apk`).

**Requirements**

- An Android phone or tablet running **Android 8.0 (API 26)** or newer
- Either a Grok / xAI account for OAuth device-code sign-in, or an xAI API key from [https://console.x.ai](https://console.x.ai)

## Install the APK

The APK is a self-built debug build distributed outside the Play Store, so Android asks you to allow installs from the app you use to open it.

1. On your phone, open the [Latest Release](https://github.com/daltonnyx/grok-book-reader/releases/latest) in your browser and download the `.apk` asset. (Or download it on a computer and copy it to the phone.)
2. Open the downloaded file from the browser's download list, the **Files** app, or **Downloads**.
3. If Android says the app is not allowed to install unknown apps, tap **Settings** on that prompt and turn on **Allow from this source** for that browser or Files app, then go back.
4. Tap **Install**.
5. If **Google Play Protect** warns about an unrecognized app, tap **More details**, then **Install anyway**.
6. Tap **Open**, or launch **Grok Book Reader** from the app drawer.

To update later, download the newer APK from the Latest Release and install it over the existing app. Your settings, sign-in, and Book Memory are kept.

## First-time setup

### 1. Sign in

Open **Settings** and choose an **Authentication Mode**:

- **Grok OAuth (Device Code)** (default): tap **Sign in with Grok**. The app shows a device code; copy it, open the sign-in page, sign in to your xAI account, and approve access. No API key is needed. Tokens stay on the device and refresh automatically. **Sign Out** clears them from this device only.
- **API Key**: paste your xAI API key. The key is stored encrypted on the device.

Tap **Test Connection** to check that authentication, translation, and TTS all work.

### 2. Choose languages and voice

Leave the defaults if you want English → Vietnamese:

- Source language: English (or **Auto detect**)
- Target language: Vietnamese
- Translation model: `grok-4.20-non-reasoning`
- Voice: Eve

Translation is language-agnostic: pick any source and target language. Speech uses Grok TTS (`POST https://api.x.ai/v1/tts`) with 20 target language options, including English, Vietnamese, Chinese, Japanese, Korean, French, German, Spanish (Spain/Mexico), Portuguese (Brazil/Portugal), and Arabic variants. Speech speed is adjustable from 0.7x to 1.5x.

### Better voices

You can use a cloned voice for reading aloud:

1. In the [xAI console](https://console.x.ai), create a custom voice by uploading a short reference clip (up to 120 seconds). For audiobooks, use a quiet recording of a single speaker reading prose naturally, ideally 90–120 seconds. Only clone a voice you have permission to use.
2. Open the three-dot menu on the voice card and select **Copy Voice ID**.
3. In the app, open **Settings → Voice** and paste it into **Custom voice ID**, or select the custom voice from the voice picker. Choose **Use built-in voice** to switch back.

Custom voices are currently available only in the United States, excluding Illinois, according to [xAI's documentation](https://docs.x.ai/developers/model-capabilities/audio/custom-voices). Without a custom voice, the built-in **orion** voice is a good choice for audiobooks.

The same settings let you turn on or off natural reading of numbers and symbols, book pronunciations, and pauses between paragraphs and dialogue. Audio quality defaults to high (44.1 kHz); standard (24 kHz) uses less data and storage. To change how a name is spoken, edit its optional **Pronunciation** field in the book's memory.

### 3. Grant permissions

On **Home**, grant:

- **Display over other apps** so the compact floating reader bar can appear over your book app
- **Accessibility Service** (`Grok Book Reader`) so the app can read page text quickly and perform automated page turns
- **Screen Capture** (optional fallback) so the app can screenshot the page and run on-device ML Kit OCR when an ebook app does not expose its text
- **Notifications** so playback controls stay available

Then tap **Start Floating Reader**.

## Read a book

1. Open your book app to the page you want.
2. Tap **Read** on the slim floating bar.
3. Grok translates the page and reads it aloud. Use Play/Pause and **Stop** at any time.
4. Tap the **Transcript** icon to open the translation card. It stays hidden until you ask for it, and it does not open automatically when playback starts or the page turns.
5. Tap **Minimize** to collapse the bar into a tiny pill against the screen edge. Tap the pill to expand the bar again.
6. Tap the **Book** icon to open the Quick Book switcher, where you can switch book profiles or turn Book Memory off.
7. Tap **Close** (`×`) to stop playback, clear the session, and dismiss the overlay.

### Reading Region

Tap **Region** on the floating bar to draw a reading box over the book text. Save it to ignore status bars, headers, page numbers, and footer controls. The same box is used for Accessibility and OCR. **Settings → Reading Region** can enable, redraw (**Select Region**), or reset the box (**Reset to Full Page**). Even without a custom box, standalone page numbers, progress lines, clocks, and short nav labels are skipped.

### Page Turning

Tap **Auto-next** on the floating bar for hands-free reading. Auto-next needs the Accessibility Service. In **Settings → Page Turning** you can configure:

- **Page-turn gesture**: Swipe Left, Swipe Right, Tap Right Edge, Tap Left Edge, or Scroll Down.
- **Settle timeout** (0.3–3.0 s, default 1.1 s): how long to wait for the new page to settle before capturing it.
- **Prefetch next page early**: capture and translate the next page a few seconds before the current audio ends (**Early turn lead time**, 0–15 s, default 6 s), so the next page starts without a gap.
- **Return to current page after prefetch** (on by default): turns back after capturing the next page so you can keep reading along, then flips forward when the next page starts speaking.
- **Proportional mid-sentence flip**: when a sentence carried over from the previous page is being read, the screen turns at the point where speech reaches the page break, based on how the source sentence is split between the two pages.
- **Continue on manual page turn** (on by default): when Auto-next is off, after a page finishes the reader shows "Waiting for next page..." and automatically translates and reads the next page as soon as you turn it yourself. The watcher stops after 10 minutes of inactivity, or right away if you tap Stop, Close, or Read, or turn Auto-next back on.

The app keeps a short cross-page context so translation and voice stay continuous, strips repeated overlap from scroll captures, and stops if the next capture matches the previous page.

### Cross-page unfinished sentences

When a page ends in the middle of a sentence, the unfinished fragment is held back and joined to the start of the next page, so the whole sentence is translated and spoken once. Paragraph breaks count as sentence boundaries, just like punctuation. Carry-over works whenever Auto-next or **Continue on manual page turn** is on.

### Code and un-speakable blocks

**Summarize code & un-speakable blocks** (in **Settings**, on by default) makes the app summarize code snippets, logs, stack traces, tables, ASCII diagrams, and similar non-prose blocks concisely in your target language instead of reading them out verbatim. Inline mentions such as `retry()` inside a normal sentence are still read as prose.

A block that runs off the bottom of a page is held separately from unfinished prose sentences and captured across the following pages (with both Auto-next and manual page-turn detection). Once normal prose resumes, the whole block is summarized once, and reading continues. If both Auto-next and manual page-turn detection are off, code on the current page is summarized right away.

### Capture mode

- **Auto**: try Accessibility first, then OCR if the page text is too thin
- **OCR Only**: always screenshot and run on-device text recognition
- **Accessibility Only**: only read text exposed by the current app

## Book Memory

Named book profiles keep glossary terms, character names, forms of address, tone/style, and a rolling summary consistent for any source and target language pair. Memory updates in the background while audio plays and survives Stop and app restarts. It can be turned off for articles or casual browsing.

- Switch profiles from the **Book** icon on the floating bar.
- Create, edit, or rename profiles in the **Books** tab.
- In **Settings → Book Memory**, cap glossary terms per book (10–100, default 100) and the Book Memory block injected into each translation prompt (1,000–5,000 characters, default 5,000). User-edited terms are kept first when the glossary cap is reached.

## Stats

The **Stats** tab tracks usage per book: pages read, translation and Book Memory tokens, TTS characters, and estimated USD cost (API-equivalent pricing), plus a grand total. Stats can be reset per book or for all books.

## Quick Test

Open **Quick Test** from the **Home** tab, paste a passage, and tap **Translate & Read** to check your sign-in, translation, and voice without opening another app.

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

- **Saved pages and offline replay.** Finished translations and TTS audio are stored locally per book and per page. Matching re-reads replay from local storage without another Grok API call, and the Books tab can browse and replay saved pages offline.
