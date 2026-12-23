<div align="center">
  <img src="assets/readify.svg" width="400" alt="Readify">
  <p>
    <img src="https://img.shields.io/badge/Android-10%2B-14171C?style=for-the-badge&logo=android&logoColor=white" alt="Android 10 or later">
    <img src="https://img.shields.io/badge/Kotlin-14171C?style=for-the-badge&logo=kotlin&logoColor=white" alt="Kotlin">
    <img src="https://img.shields.io/badge/TypeScript-14171C?style=for-the-badge&logo=typescript" alt="TypeScript">
    <a href="LICENSE"><img src="https://img.shields.io/badge/license-GPL--3.0--or--later-00876F?style=for-the-badge" alt="GPL-3.0 or later"></a>
  </p>
  <p>Listen to articles, Substack posts and PDFs on Android.<br>
  Share a page from your browser, follow the highlighted words or put the phone in your pocket.</p>
  <p>
    <a href="https://github.com/Nomadcxx/readify-app/releases/latest/download/Readify.apk"><strong>Download Readify.apk</strong></a>
    · <a href="#install">Install</a>
    · <a href="docs/guide.md">Guide</a>
    · <a href="#privacy-and-costs">Privacy and costs</a>
    · <a href="https://github.com/Nomadcxx/readify">Browser extension</a>
  </p>
</div>

<p align="center">
  <img src="assets/list.webp" width="32%" alt="The home screen with two articles up next and a list of articles, a PDF and pasted text, each with its progress">
  <img src="assets/article.webp" width="32%" alt="An article about owls with the current sentence and word highlighted above the player">
  <img src="assets/pdf.webp" width="32%" alt="A two-column PDF with the current sentence and word highlighted on its page">
</p>

<details>
<summary><strong>More</strong> · Choosing a voice</summary>

<img src="assets/voices.webp" width="300" alt="A list of voices with their languages and a search field">

</details>

The pictures show sample texts and a simulated speech provider.

> [!NOTE]
> This is an early version. It is not on Google Play, so you install and update it yourself.

## What it does

- **Web articles:** share a page from your browser and pick Readify. It takes out the article and leaves behind menus, promoted stories, newsletter invitations and comments.
- **Substack and subscriptions:** sign in on the site's own page inside Readify to open the posts you pay for. If only a preview is free, Readify says so.
- **PDFs:** share or open a file, or follow a link to one. Readify shows its real pages, reads columns in order and leaves out repeated headers, footers and page numbers.
- **Any text:** paste it, or select it in another app and choose **Listen with Readify**.
- **Your list:** everything you open keeps its place until you remove it. Line up what comes next, and it plays on with the screen off.

Tap any line to listen from there. Scroll away to check something, then press **Follow Reading** to return.

## Install

You need Android 10 or later.

1. On your phone, [download **Readify.apk**](https://github.com/Nomadcxx/readify-app/releases/latest/download/Readify.apk).
2. Open the file. Android asks you to allow installs from your browser the first time.

To update, install the newer APK over the old one. Your list and settings stay.

<details>
<summary><strong>Build from source (optional)</strong></summary>

You need JDK 17, Node.js 24, [pnpm 12](https://pnpm.io/installation) and the [Android SDK](https://developer.android.com/studio). Turn on USB debugging on the phone and connect it.

```bash
git clone https://github.com/Nomadcxx/readify-app.git
cd readify-app/android
export JAVA_HOME=/path/to/jdk-17 ANDROID_HOME=/path/to/android-sdk
./gradlew installDebug
```

To update, run `git pull --ff-only` and the last command again.

Your own build is signed with a different key, so Android won't install the APK from Releases over it, or the other way round. Switching means uninstalling first, which deletes your list, keys and sign-ins.

</details>

### First listen

Open Settings, choose who reads to you, then press **Test** and **Save**. **Phone voice** needs no account. Then share an article from your browser, pick Readify and press Play.

## Voices

| Choice | What it needs | Highlighting |
| --- | --- | --- |
| Speechify | Your Speechify API key | Each word |
| OpenAI-compatible server | A server address, and a key if the server wants one | The current passage |
| Phone voice | Nothing. It works offline and is free | The current passage |

A server at home works too, such as `http://192.168.1.20:8880/v1`. See [Choose a voice](docs/guide.md#choose-a-voice).

Readify is an independent project. Speechify, OpenAI and Substack have no affiliation with it.

## Privacy and costs

- There is no Readify account, server or analytics. Articles and PDFs are prepared on the phone.
- The voice provider you choose receives the text you play, including text from PDFs, and may charge for it. The phone voice sends nothing through Readify, though some voices on your phone may use the network.
- Readify asks for the passage you hear and the two after it, never the whole text. The player shows how many characters were charged, and Readify asks first when a long text is about to cost money.
- API keys are encrypted on the phone and left out of Android backups.

The guide has [more on costs](docs/guide.md#costs) and [privacy](docs/guide.md#privacy).

## Limits

- Reading paid Substack posts after signing in has had little testing so far.
- Scanned PDFs without text need text recognition (OCR) from another app first.
- Tables, formulas and labels in figures are read as they stand, which can sound odd.
- Some sites hide or cut their articles in ways Readify can't see past. Copy the text and paste it instead.

## Development

The app in [`android/`](android) is written in Kotlin with Jetpack Compose. It shows articles and PDFs in an offline page written in TypeScript, in [`src/`](src), which Gradle builds into the app. The code that finds and highlights text comes from the [Readify extension](https://github.com/Nomadcxx/readify).

```bash
pnpm install && pnpm typecheck && pnpm test   # the page
cd android
./gradlew lintDebug testDeviceUnitTest        # the app
./gradlew connectedDeviceAndroidTest          # on a connected phone
```

The phone tests use a separate app called Readify tests and a fake voice provider, so they cost nothing and leave your own Readify alone.

## Credits

[PDF.js](https://mozilla.github.io/pdf.js/) by Mozilla (Apache 2.0) draws the PDFs. The reading typeface is [Literata](https://github.com/googlefonts/literata) (SIL Open Font License), and the icons come from [Lucide](https://lucide.dev) (ISC). The list of ad servers is the [AdAway default blocklist](https://github.com/AdAway/adaway.github.io) by Kicelo, Dominik Schuermann and contributors ([CC BY 3.0](https://creativecommons.org/licenses/by/3.0/)).

## License

[GPL-3.0-or-later](LICENSE)

---

<a href="https://github.com/Nomadcxx"><img src="https://raw.githubusercontent.com/Nomadcxx/Nomadcxx/main/assets/rama-mark.svg" height="22" alt="RAMA"></a> · terminal-native tooling for the linux desktop.<br>
[More projects →](https://github.com/Nomadcxx) · [Sponsor](https://github.com/sponsors/Nomadcxx) ❤️
