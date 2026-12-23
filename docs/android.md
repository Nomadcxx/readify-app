# Readify for Android

Listen to web articles, PDFs and text, with the current sentence and word highlighted. It needs Android 10 or later. This is an early version.

## Build and install

You need JDK 17, Node.js, pnpm and the Android SDK. Turn on USB debugging on the phone and connect it.

```bash
pnpm install
cd android
export JAVA_HOME=/path/to/jdk-17 ANDROID_HOME=/path/to/android-sdk
./gradlew installDebug
```

The build also compiles the reader page from `src/android-reader`, so a change there needs no extra step.

`./gradlew testDeviceUnitTest` runs the unit tests. `./gradlew connectedDeviceAndroidTest` runs the tests on the connected phone, in a separate app called Readify tests. It is uninstalled afterwards, and your own Readify is left alone.

## Listen to a web article

The quickest way is to share a page from Brave, Chrome or the Substack app and pick Readify. The article opens in the reader, ready to play. If the page needs you first, for example to sign in, Readify shows it instead.

To start from a link:

1. Paste it and press **Open page**.
2. Close any cookie banner. The card at the bottom shows the title and listening time of what Readify found.
3. Press **Listen**.

Opening an article you have already started goes on from where you stopped.

Readify leaves out what sites put around their articles, such as promoted stories, newsletter invitations and comments. It also blocks requests to known ad servers. You can turn that off in Settings, under Websites. Substack and sign-in pages are never filtered.

You can also select text in another app and choose **Listen with Readify**. Shared or selected text waits in the app until you press Listen.

### Substack and other subscriptions

If only a preview is free, Readify says so and offers to sign in. You can also sign in to Substack from Settings, under Websites. You sign in on the site's own page and stay signed in until you press **Sign out of all**.

If Substack emails you a sign-in link, copy it and paste it into Readify. Opened in another browser, it signs in that browser instead.

## Listen to a PDF

Share a PDF from another app and pick Readify, or press the page icon on the home screen. A link that leads to a PDF works too. The file opens with its own pages, ready to play.

- **Start anywhere:** tap a line to listen from there. Pinch to enlarge the page.
- **Order:** Readify reads down one column and then the next. It joins words split at the end of a line and sentences that go on over the page. It leaves out page numbers, and headers and footers that repeat.
- **Scans:** a file with only pictures of pages has no text to read. A scanning app with text recognition (OCR) can add it. If only some pages lack text, Readify says how many.
- **Limits:** files up to 200 MB, without a password. Tables, formulas and labels in figures are read as they stand, which can sound odd.

Readify keeps its own copy of the file until you remove it from your list.

## Your list

Everything you open stays on the home screen until you remove it. The ring around each Play button shows how much you have heard. Press it to go on from there, or tap the title to read along.

- **Remove:** open an item's menu, swipe it to the left, or press the bin in the reader. **Undo** is offered for a few seconds, and then the text or PDF is deleted from the phone.
- **Up next:** choose **Add to Up next** or **Play next** in an item's menu. When an article ends, the next one starts, also with the screen off. If you remove the article that is playing, Readify goes on with the next one.
- Opening another article never stops the one you are hearing. Readify asks whether to play it now or later.

## Choose a voice

Open Settings, choose who reads to you, then press **Test** and **Save**.

| Choice | What it needs | Highlighting |
| --- | --- | --- |
| Speechify | Your Speechify API key | Each word |
| OpenAI-compatible server | A server address, and a key if the server wants one | The current passage |
| Phone voice | Nothing. It works offline and is free | The current passage |

Tap the voice's name in the player to switch voices. The passage being read starts again in the new voice.

For a server at home, enter its address, such as `http://192.168.1.20:8880/v1`. Android 17 asks whether Readify may reach your local network. Plain `http://` works only for the phone itself and your own network. Anything else needs `https://`.

## Costs

- Readify asks for the passage you hear and the two after it, never the whole text.
- Passages you have heard stay on the phone, up to 150 MB, so hearing them again is free.
- The player shows how many characters your provider has charged for.
- Readify asks first when more than 50,000 characters are left to read with a paid voice. Up next stops before such a text.
- It never changes provider unless you ask it to.

## Privacy

There is no Readify account, server or analytics. Articles and PDFs are prepared on the phone, and web pages have no access to your keys or saved text. Pages open over `https://` only. The provider you choose receives the text you play. Your text, PDFs, position and audio stay on the phone and are left out of Android backups. API keys are encrypted with a key held in Android's keystore.

## Credits

The list of ad servers comes from the [AdAway default blocklist](https://github.com/AdAway/adaway.github.io) by Kicelo, Dominik Schuermann and contributors, under [CC BY 3.0](https://creativecommons.org/licenses/by/3.0/). It is updated only with the app.
