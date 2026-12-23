<div align="center">
  <img src="public/readify.svg" width="400" alt="Readify">
  <p>
    <img src="https://img.shields.io/badge/Chromium-116%2B-14171C?style=for-the-badge&logo=googlechrome&logoColor=white" alt="Chromium 116+">
    <img src="https://img.shields.io/badge/Manifest-V3-14171C?style=for-the-badge" alt="Manifest V3">
    <img src="https://img.shields.io/badge/TypeScript-14171C?style=for-the-badge&logo=typescript" alt="TypeScript">
    <a href="LICENSE"><img src="https://img.shields.io/badge/license-GPL--3.0--or--later-00876F?style=for-the-badge" alt="GPL-3.0 or later"></a>
  </p>
  <p>Listen to web pages and PDFs in Chromium. Start at any paragraph or select a few lines.<br>
  Follow the highlighted text, switch voices or keep listening in another tab.</p>
  <p>
    <a href="https://github.com/Nomadcxx/readify/releases/latest/download/Readify.zip"><strong>Download Readify.zip</strong></a>
    · <a href="#installation">Installation</a>
    · <a href="https://github.com/Nomadcxx/readify/releases">Releases</a>
  </p>
</div>

<img src="assets/showcase.webp" width="100%" alt="Readify highlights each word in an article about barn owls as the floating player reads the paragraph">

<details>
<summary><strong>Preview Readify</strong> · Toolbar, voices and PDF reader</summary>

#### Toolbar and voice picker

<img src="assets/popup.webp" width="340" align="top" alt="Readify toolbar with page playback, PDF reader and speed controls">
<img src="assets/voices.webp" width="380" align="top" alt="Dark floating player with the voice picker, model choices and saved voices">

#### PDF reader

![A local PDF with the current sentence and spoken word highlighted](assets/pdf.webp)

These previews use a sample article and a simulated speech provider.

</details>

## Quick Links

[Listening guide](docs/guide.md) · [Voice setup](docs/guide.md#voices) · [Privacy and costs](docs/guide.md#privacy-and-costs) · [Shortcuts](#keyboard-shortcuts) · [Android app (early version)](docs/android.md)

> [!NOTE]
> You can use a browser voice without an API key. If you choose a cloud voice, your provider receives the text you play, including passages from local PDFs. Usage charges may apply.

## Installation

### A · Install the prebuilt extension (recommended)

1. [Download **Readify.zip**](https://github.com/Nomadcxx/readify/releases/latest/download/Readify.zip) and extract it. Keep the `Readify` folder somewhere permanent. Your browser loads the extension from that folder.
2. Open `chrome://extensions` in Chrome or Chromium, or `brave://extensions` in Brave. Turn on **Developer mode**.
3. Click **Load unpacked** and select the `Readify` folder that contains `manifest.json`.

**Missing manifest?** GitHub's **Code → Download ZIP** gives you the source files. Download **Readify.zip** from [Releases](https://github.com/Nomadcxx/readify/releases/latest) and select the folder with `manifest.json` at its top level.

<details>
<summary><strong>Update Readify</strong></summary>

Download the latest **Readify.zip** and extract it to a temporary location. Replace the old extension folder with the new one at the same path. Click **Reload** on the Readify card in your browser's extensions page and refresh open articles. Keep the extension installed throughout to preserve your settings.

</details>

<details>
<summary><strong>B · Build from source (optional)</strong></summary>

For development, install Git, Node.js 24 and [pnpm 12](https://pnpm.io/installation).

```bash
git clone https://github.com/Nomadcxx/readify.git
cd readify
pnpm install --frozen-lockfile
pnpm build
```

Follow steps 2 and 3 above and select `dist/`. To update, run `git pull --ff-only` in the same checkout, repeat the two pnpm commands and click **Reload** on the Readify card.

</details>

### First listen

Open Readify from the toolbar and click the gear. Under **Default TTS Provider**, choose **Browser Web Speech (Free)** and click **Save Changes**. For Speechify, ElevenLabs or an OpenAI-compatible server, follow the [voice setup guide](docs/guide.md#voices).

Open an article in a new tab. Select a paragraph and click **Listen**, or choose **Listen to Page** from the toolbar.

## Reading controls

Hover over a paragraph and click the play button in the margin to start there. Click the voice name to switch providers or the speed button to change pace. Scroll away to check a reference, then click **Follow Reading** to return.

For a PDF, open **PDF Reader** and drop in a file with selectable text. Click a paragraph or choose **Listen from Start**. [Opening web PDFs and scanned documents](docs/guide.md#pdfs)

### Keyboard shortcuts

| Shortcut | Action |
| --- | --- |
| `Alt+Shift+P` | Start, pause or resume the page |
| `Alt+Shift+S` | Read selected text |
| `Alt+Shift+←` | Go to the previous passage |
| `Alt+Shift+→` | Go to the next passage |

Change bindings at `chrome://extensions/shortcuts`. A passage can span several sentences.

## Voices and highlighting

| Provider | What you need | Highlighting |
| --- | --- | --- |
| Browser Web Speech | A browser or system voice | Word timing depends on the voice |
| Speechify AI | A developer API key | Sentence and word |
| ElevenLabs | An API key and voice ID | Sentence and word |
| OpenAI / Local TTS | An OpenAI-compatible speech endpoint | Current passage |

Readify is an independent project. Speechify, ElevenLabs and OpenAI have no affiliation with it.

## Development

```bash
pnpm typecheck
pnpm test
pnpm build
pnpm test:e2e
```

The [end-to-end test](tests/e2e/extension.spec.ts) launches `/usr/bin/chromium` with a temporary profile. It uses a local speech server and a generated PDF, so you don't need credentials.

## Documentation

See the [listening guide](docs/guide.md) for local server setup, voice filters, skip rules and troubleshooting. Check [what Readify stores](docs/guide.md#privacy-and-costs) before importing settings or playing confidential material.

## License

[GPL-3.0-or-later](LICENSE)

---

<a href="https://github.com/Nomadcxx"><img src="https://raw.githubusercontent.com/Nomadcxx/Nomadcxx/main/assets/rama-mark.svg" height="22" alt="RAMA"></a> · terminal-native tooling for the linux desktop.<br>
[More projects →](https://github.com/Nomadcxx) · [Sponsor](https://github.com/sponsors/Nomadcxx) ❤️
