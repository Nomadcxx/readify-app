import { describe, expect, it } from 'vitest';
import {
  extractPageDocument,
  findChunkIndexForElement,
} from '../../src/content/extractor';
import { SKIP_RULES } from './skip-rules';

describe('extractPageDocument', () => {
  it('extracts main article prose while skipping nav, footer, aside, cookie banner, and code blocks', () => {
    document.body.innerHTML = `
      <header><nav><a href="/">Home</a> <a href="/about">About</a></nav></header>
      <div class="cookie-banner"><p>We use cookies across this website to track sessions.</p></div>
      <main>
        <article>
          <h1>Understanding Neural Speech Synthesis</h1>
          <p id="para-1">Modern streaming text to speech delivers natural prosody [1] in real time.</p>
          <pre><code>const x = 42; console.log(x);</code></pre>
          <p id="para-2">Word level speech marks align audio timing precisely with webpage paragraphs.</p>
        </article>
      </main>
      <aside><p>Subscribe to our daily newsletter for updates.</p></aside>
      <footer><p>Copyright 2026 Example Corp.</p></footer>
    `;

    const extracted = extractPageDocument(document, SKIP_RULES);
    const fullText = extracted.chunks.map((c) => c.text).join(' ');

    expect(fullText).toContain('Understanding Neural Speech Synthesis');
    expect(fullText).toContain('Modern streaming text to speech delivers natural prosody in real time.');
    expect(fullText).toContain('Word level speech marks align audio timing precisely with webpage paragraphs.');
    expect(fullText).not.toContain('Home');
    expect(fullText).not.toContain('cookies');
    expect(fullText).not.toContain('console.log');
    expect(fullText).not.toContain('newsletter');
    expect(fullText).not.toContain('Copyright');

    const p2 = document.getElementById('para-2')!;
    const idx = findChunkIndexForElement(extracted, p2);
    expect(idx).toBeGreaterThanOrEqual(0);
    expect(extracted.chunks[idx].text).toContain('Word level speech marks');
  });

  it('traverses open Shadow DOM hosts and marks blocks as inShadowRoot', () => {
    document.body.innerHTML = '<div id="shadow-host"></div>';
    const host = document.getElementById('shadow-host')!;
    const shadow = host.attachShadow({ mode: 'open' });
    shadow.innerHTML = `
      <article>
        <p>This paragraph lives inside an open shadow root component and should be read aloud.</p>
      </article>
    `;

    const extracted = extractPageDocument(document, SKIP_RULES);
    expect(extracted.blocks.length).toBe(1);
    expect(extracted.blocks[0].inShadowRoot).toBe(true);
    expect(extracted.blocks[0].spokenText).toContain('open shadow root component');
  });
});
