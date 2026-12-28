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
  above that. Changing the speed while reading recalculates the time left for the word or sentence on screen.
- **Word mode and sentence mode.** A Word / Sentence switch above the controls changes the reading unit, also in the middle
  of reading. In sentence mode the whole sentence is shown at once and stays on screen for the time its words would take
  one at a time, with the same pauses for commas, full stops and paragraphs.
- **Full-screen reader.** Reading starts in a full-screen window that covers the app below, including the status and
  navigation bars. Tapping the text pauses or resumes; ✕ closes it and brings back the floating bubble.
- **Spanish translation** in addition to English and German.
- **GitHub Actions build.** Every push runs the unit tests, builds the debug APK and uploads it as the
  `pivotword-debug-apk` artifact on the workflow run page. The debug APK is labelled "Pivotword Fork" and installs next
  to the original app (`io.github.lbruegg.pivotword.debug`).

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
- **Easy to catch up.** Jump back a sentence, or tap the word to pause.
- **Word or sentence.** Read one word at a time or a whole sentence at a time.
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

Reading starts at the topmost visible paragraph. To start somewhere else, hold the bubble,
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
- Only your app selection, the speed and the bubble position are stored, never the text you read.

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
- Languages written without spaces or from right to left are not supported.

## Build

You need JDK 17 and the Android SDK (platform 35).
Point `ANDROID_HOME` at your SDK, or set `sdk.dir` in `local.properties`.

```bash
./gradlew testDebugUnitTest installDebug
```

The debug build installs next to the released app as a separate app.

## License

Copyright (C) 2026 lbruegg

Pivotword is free software under the [GNU General Public License, version 3](LICENSE).
You may use, change and share it. If you distribute it or a modified version, you have to pass on the source code
under the same license.
