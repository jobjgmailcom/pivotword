![Pivotword: speed reading for the text that is already on your Android screen](docs/images/banner.png)

# Pivotword

**Read articles, stories and reports one word at a time, right in the app where you found them.**
No copying, no sharing, no importing. Tap the floating bubble and start reading.

**[Download the APK](https://github.com/lbruegg/pivotword/releases/latest)** · Android 6 or newer · free and open source (GPLv3) · no internet permission

<p align="center">
  <img src="docs/images/demo.gif" width="560" alt="Tapping the bubble opens a window that shows the page word by word">
</p>

## Changes in this fork

This repository is a fork of [lbruegg/pivotword](https://github.com/lbruegg/pivotword). Compared to the original it adds:

- **Any speed from 1 to 1000 words per minute.** Tap the speed number in the controls to type an exact value on a built-in
  keypad (for example 5, 13 or 24 words per minute). The −/+ buttons step by 1 below 30 wpm, by 5 below 100 wpm and by 25
  above that. Changing the speed while reading recalculates the time left for the word or block on screen.
- **Word, phrase and sentence modes.** A Word / Phrase / Sentence switch above the controls changes the reading unit,
  also in the middle of reading. Phrase mode splits text at natural pauses (commas, semicolons, colons, dashes and
  sentence endings). A phrase without pauses stays whole up to a configurable limit of **20 words** by default
  (adjustable from 5 to 40 in the **Aa** editor); only longer phrases are split evenly into parts (for example 10 words
  with a limit of 6 become 5 and 5, never 7 and 1). Phrase and sentence blocks stay on screen for the time their words
  would take one at a time, with the same pauses for commas, full stops and paragraphs. In word mode the red pivot
  letter stays fixed; blocks are wrapped and centred in a fixed text area.
- **Adjustable soft transition.** Phrase and sentence modes cross-fade from the previous block to the next. The duration
  can be set in the **Aa** editor from instant (0 ms) to 300 ms in 20 ms steps; the default is a soft 140 ms fade. It
  runs inside the reading time without shortening it and is capped at a quarter of each block's display time, so fast
  speeds and short phrases still show the text fully. Word mode stays instant.
- **Full-screen reader.** Reading starts in a full-screen window that covers the app below edge to edge, including the
  status and navigation bars, display cutouts and the top gesture area. The system bars are hidden (and restored when
  the reader closes), so the top strip no longer shows the notification pull-down. Tapping the text pauses or resumes.
- **Minimal controls while reading.** Three dim dark-blue buttons blend into the background and stay visible over the
  text: pause/play (one button that switches between ❚❚ and ▶), a ✕ in the bottom-right corner to show or hide the
  controls, and a ✕ in the top-right corner to close the reader. The hidden controls (mode switch, **Aa**, jump back,
  speed) appear when tapping the bottom ✕; tapping it again hides them. The three mode buttons (word, phrase,
  sentence) also use dim dark-blue backgrounds and labels instead of white, blending with the reading background.
  Controls use dark blue tones close to the background only, with no orange accent or white icons; the rest of the
  screen stays dark and empty.
- **Built-in reading fonts and text sizes.** The **Aa** button in the reader opens a list of five fonts included in the
  app, each shown with a sample in its own typeface: Atkinson Hyperlegible, Lexend, Literata, OpenDyslexic and Andika
  (plus the system font), the text sizes Normal, Large and Extra large, the maximum words per phrase and the block
  transition duration. All are remembered between sessions.
- **Picks up where you left off.** Leaving a page saves the last sentence or phrase on screen as a hash (never as
  readable text). Tapping the bubble again on the same page starts at that sentence, also after reopening the app,
  instead of at the top of the page. If the app reopened further up in a long page, the reader scrolls down a few
  screens to find the spot;
  if it is not there (another page or article), reading starts at the top as before.
- **Spanish translation** in addition to English and German.
- **GitHub Actions build.** Every push runs the unit tests, builds the debug APK and uploads it as the
  `pivotword-debug-apk` artifact on the workflow run page. The debug APK is labelled "Pivotword Fork" and installs next
  to the original app (`io.github.lbruegg.pivotword.debug`). Builds are signed with the fork's own fixed key when the
  `SIGNING_KEYSTORE_BASE64`, `SIGNING_STORE_PASSWORD` and `SIGNING_KEY_ALIAS` repository secrets are set, so newer builds
  install over older ones without uninstalling.

## Why it helps

When you read a page, your eyes keep jumping from word to word and line to line.
Pivotword takes the jumps away: every word appears in the same place, with one red letter that never moves.
This method is called RSVP, short for rapid serial visual presentation.

<p align="center">
  <img src="docs/images/screen-1.png" width="24%" alt="A page of text with the floating bubble at the right edge">
  <img src="docs/images/screen-2.png" width="24%" alt="The reading window showing a single word with one red letter">
  <img src="docs/images/screen-4.png" width="24%" alt="The dimmed page with the hint: Tap the text where you want to start">
  <img src="docs/images/screen-3.png" width="24%" alt="The list in which you select the apps to read in">
</p>

## Features

- **Works where you read.** Use it in your browser, news app or e-book app, as long as the app shows real text.
- **Start anywhere.** Hold the bubble, then tap the text, and reading begins with that sentence.
  Handy for skipping to the comments or picking up a book in the middle of a page.
- **Keeps going by itself.** It scrolls down and reads on until the end of the page or chapter.
- **Natural rhythm.** Commas, full stops and paragraphs get a longer pause.
- **Your speed.** Choose from 1 to 1000 words per minute while you read, or type an exact value.
- **Easy to catch up.** Jump back a word, phrase or sentence, or tap the text to pause.
- **Word, phrase or sentence.** Read one word at a time, a phrase at a time or a whole sentence at a time, with an
  optional soft transition between blocks.
- **Fonts for long reading.** Choose Atkinson Hyperlegible, Lexend, Literata, OpenDyslexic or Andika, and a text size
  that suits you.
- **English, German and Spanish.** The app follows the language of your device.
- **Out of the way.** Move the bubble wherever you like; the reading window opens full screen.
- **Private.** Your text stays on your device. No internet permission, no ads, no tracking, no account.
  [Check it yourself](#privacy).

## Install

1. Download the APK from [Releases](https://github.com/lbruegg/pivotword/releases/latest) and open it on your device.
2. Open Pivotword and select the apps you want to read in.
3. Tap "Open accessibility settings" and turn on "Pivotword". If Android reports a
   restricted setting, open the app info of Pivotword, tap the three-dot menu and allow restricted settings.
4. Open something to read and tap the bubble, or hold it to choose where to start.

Tapping the bubble continues at the last sentence you saw on that page. To start somewhere else, hold the bubble,
then tap the text at that spot, or swipe to cancel.
When it says "End", go to the next chapter or page and press play.

## Privacy

The app uses an Android accessibility service, because that is how one app can read text shown by another.
That is a powerful permission, so here is what this one does with it:

- It only reads in the apps you select. None are selected at first. While the bubble or reading window is open,
  it also checks which app is in front, so it can hide itself.
- It reads text only after you tap the bubble, or hold it and then tap the text.
  It keeps the text in memory until you close the reading window.
- The reading window doesn't show up in screenshots or recordings, and it closes when the screen turns off.
- It has no internet permission and doesn't pass your text on to other apps.
- Only your app selection, the speed, the bubble position, the reading mode, the reading font, size, maximum words per
  phrase and transition, and a fingerprint of the last sentence or phrase per app are stored, never the text you read.
  The fingerprint is a numeric hash of that block's words
  together with how many words it covers; it is used only to find the same block again and cannot be turned back
  into readable text.

You don't have to take my word for it:

- **On your device:** open the app info of Pivotword and look at its permissions. Internet access isn't listed.
- **In the APK:** `aapt2 dump permissions pivotword-1.3.apk` lists no permissions at all.
- **In the code:** see the [manifest](app/src/main/AndroidManifest.xml) and the
  [service that reads the text](app/src/main/java/io/github/lbruegg/pivotword/ReaderService.kt).
- **Your download:** the release page shows the SHA-256 checksum of the APK.

## Limitations

- Tested on one Android 17 tablet and emulated phones with Android 6, 9, 11 and 16 so far, not yet on a real phone.
- Very old browsers, such as the one that came with Android 6, don't offer the text of web pages in a readable form.
- Text has to be available to accessibility services. Apps that draw pages as images won't work.
  The same goes for apps that offer their text only as a description, such as many Flutter apps.
- On Android 7 and older, and in apps that don't tell where each letter is, a chosen starting point is estimated.
  It can be off by several sentences, or by more if the paragraph is partly off screen.
- On web pages, menus and captions that are on screen are read as well. If a fixed bar changes its text while
  scrolling, such as a progress display, some paragraphs may be repeated.
- It scrolls down, but doesn't turn pages sideways. In a paged reader, turn the page yourself and press play.
  If you return to a different page than the one you left, reading starts at the top of that page.
- In a long scrollable page that reopened at the top, finding the last block takes a moment per screen and stops
  after about twelve screens; if the spot isn't found, reading starts at the top.
- Languages written without spaces or from right to left are not supported.

## Build

You need JDK 17 and the Android SDK (platform 35).
Point `ANDROID_HOME` at your SDK, or set `sdk.dir` in `local.properties`.

```bash
./gradlew testDebugUnitTest installDebug
```

The debug build installs next to the released app as a separate app.

Signing key: put `release.jks` and a `signing.properties` with `storePassword` and `keyAlias` in
`~/.android/reader-app/` and both the release build and the debug fork build are signed with it. In GitHub Actions the
workflow restores the same files from the repository secrets `SIGNING_KEYSTORE_BASE64` (base64 of `release.jks`),
`SIGNING_STORE_PASSWORD` and `SIGNING_KEY_ALIAS`.

The five reading fonts are distributed under the SIL Open Font License 1.1; their license texts are in
`app/src/main/assets/licenses/`.

## License

Copyright (C) 2026 lbruegg

Pivotword is free software under the [GNU General Public License, version 3](LICENSE).
You may use, change and share it. If you distribute it or a modified version, you have to pass on the source code
under the same license.
