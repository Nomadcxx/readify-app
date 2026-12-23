import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { startReader } from '../../src/android-reader/index';
import { parseHostMessage } from '../../src/android-reader/protocol';
import { renderText } from '../../src/android-reader/text-document';
import * as extractor from '../../src/content/extractor';
import { extractPageDocumentFromRoot } from '../../src/content/extractor';
import { OVERLAY_HOST_ID } from '../../src/content/extractor/shadow-walker';
import { DualLayerHighlighter } from '../../src/content/highlighter';
import type { ActiveSyncPosition, HighlightSettings, SkipRules } from '../../src/shared/types';

const NO_SKIPS: SkipRules = {
  skipHeadersFooters: false,
  skipUrls: false,
  skipCitations: false,
  skipParentheses: false,
  skipCodeBlocks: false,
  skipTables: false,
};

const HIGHLIGHT: HighlightSettings = {
  enabled: true,
  autoScroll: false,
  sentenceLightColor: 'rgba(99, 102, 241, 0.16)',
  wordLightColor: 'rgba(79, 70, 229, 0.36)',
  sentenceDarkColor: 'rgba(129, 140, 248, 0.22)',
  wordDarkColor: 'rgba(165, 180, 252, 0.45)',
  renderMode: 'overlay',
};

const POSITION: ActiveSyncPosition = {
  chunkIndex: 0,
  blockId: 'blk-0',
  sentenceIndex: 0,
  wordStartInBlock: 0,
  wordEndInBlock: 5,
  wordValue: 'Hello',
  currentTimeMs: 0,
  durationMs: 1000,
};

function loadText(text: string, extra: Record<string, unknown> = {}) {
  return {
    type: 'load-text',
    documentId: 'd1',
    title: 'Title',
    text,
    skipRules: NO_SKIPS,
    highlight: HIGHLIGHT,
    ...extra,
  };
}

function openReader() {
  const sent: any[] = [];
  const host = {
    onmessage: null as ((event: MessageEvent) => void) | null,
    postMessage: (raw: string) => void sent.push(JSON.parse(raw)),
  };
  (window as any).readifyHost = host;
  startReader(window);
  const send = (message: unknown) =>
    host.onmessage!({ data: JSON.stringify(message) } as MessageEvent);
  return { sent, send };
}

/**
 * jsdom has no layout, so the tests supply one: every UTF-16 unit is 10px wide on
 * a 20px line, wrapping after `perLine` units, with line boxes 30px apart. As a
 * browser may, it gives no rect for a range that cuts a character in pieces.
 */
function layOut(perLine = 1000) {
  (Range.prototype as any).getClientRects = function (this: Range) {
    const text = this.startContainer.textContent!;
    const whole = new Intl.Segmenter(undefined, { granularity: 'grapheme' }).segment(text);
    const cuts = (i: number) => i < text.length && whole.containing(i)!.index !== i;
    if (cuts(this.startOffset) || cuts(this.endOffset)) return [];
    const top = Math.floor(this.startOffset / perLine) * 30;
    const left = (this.startOffset % perLine) * 10;
    const right = left + (this.endOffset - this.startOffset) * 10;
    return [{ left, right, top, bottom: top + 20, height: 20 }];
  };
}

/**
 * Taps at (x, y), where the browser would put the caret at `offset`. By default
 * the point is on the left half of the character after the caret.
 */
function tap(target: Element, node: Node, offset: number, x = offset * 10 + 2, y = 10) {
  (document as any).caretRangeFromPoint = () => {
    const range = document.createRange();
    range.setStart(node, offset);
    return range;
  };
  target.dispatchEvent(new MouseEvent('click', { bubbles: true, clientX: x, clientY: y }));
}

const paragraphs = () => [...document.querySelectorAll('p')];

beforeEach(() => {
  document.body.replaceChildren();
});

afterEach(() => {
  delete (window as any).readifyHost;
  delete (document as any).caretRangeFromPoint;
  delete (Range.prototype as any).getClientRects;
  window.getSelection()?.removeAllRanges();
  vi.restoreAllMocks();
});

describe('renderText', () => {
  it('makes one paragraph per blank-line block and never parses markup', () => {
    const root = renderText(document, 'T', 'One.\n\n<img src=x onerror=alert(1)>');
    expect(root.querySelectorAll('p')).toHaveLength(2);
    expect(root.querySelector('img')).toBeNull();
  });

  it('shows the title outside the readable root and replaces earlier content', () => {
    renderText(document, 'Old', 'Old text.');
    const root = renderText(document, '<b>New</b>', 'First line\r\nsecond line.\r\n \r\nNext.');
    expect(root.isConnected).toBe(true);
    expect(document.querySelector('h1')?.textContent).toBe('<b>New</b>');
    expect(root.querySelector('h1')).toBeNull();
    expect(paragraphs().map((p) => p.textContent)).toEqual(['First line\nsecond line.', 'Next.']);
  });

  it('marks a short first line without a full stop as the headline', () => {
    const headline = (text: string) => renderText(document, '', text).querySelector('.headline');
    expect(headline('How owls fly\n\nA barn owl is quiet.')?.textContent).toBe('How owls fly');
    expect(headline('A barn owl is quiet.\n\nVery quiet.')).toBeNull();
    expect(headline('How owls fly')).toBeNull();
    expect(headline('Two\nlines\n\nMore.')).toBeNull();
  });

  it('keeps offsets correct after emoji', () => {
    const root = renderText(document, '', '👩‍🚀 Hello there.');
    const { chunks, blocks } = extractPageDocumentFromRoot(document, root, NO_SKIPS);
    const at = blocks[0].spokenText.indexOf('Hello');
    expect(chunks[0].text.slice(at - chunks[0].blockCharOffset).startsWith('Hello')).toBe(true);
  });
});

describe('parseHostMessage', () => {
  it('rejects malformed messages', () => {
    expect(parseHostMessage('{"type":"load-text"}')).toBeNull();
    expect(parseHostMessage('nope')).toBeNull();
    expect(parseHostMessage('null')).toBeNull();
    expect(parseHostMessage('[]')).toBeNull();
    expect(parseHostMessage('{"type":"launch"}')).toBeNull();
  });

  it('accepts each message type', () => {
    for (const message of [
      loadText('Hi.'),
      { type: 'sync', documentId: 'd1', position: POSITION },
      {
        type: 'sync',
        documentId: 'd1',
        position: { ...POSITION, sentenceEndIndex: 1, chunkEndInBlock: 9, pageNumber: 2 },
      },
      { type: 'clear' },
      { type: 'resume-follow' },
    ]) {
      expect(parseHostMessage(JSON.stringify(message))).toEqual(message);
    }
  });

  it('rejects wrong field types, nested ones included', () => {
    const sync = (position: unknown) => ({ type: 'sync', documentId: 'd1', position });
    for (const message of [
      loadText('Hi.', { documentId: 1 }),
      loadText('Hi.', { title: null }),
      loadText('Hi.', { text: ['Hi.'] }),
      loadText('Hi.', { skipRules: { ...NO_SKIPS, skipUrls: 'no' } }),
      loadText('Hi.', { skipRules: {} }),
      loadText('Hi.', { highlight: { ...HIGHLIGHT, enabled: 1 } }),
      loadText('Hi.', { highlight: { ...HIGHLIGHT, wordDarkColor: undefined } }),
      loadText('Hi.', { highlight: { ...HIGHLIGHT, renderMode: 'css' } }),
      { type: 'sync', position: POSITION },
      sync(null),
      sync({ ...POSITION, blockId: 3 }),
      sync({ ...POSITION, wordStartInBlock: '0' }),
      sync({ ...POSITION, durationMs: undefined }),
      sync({ ...POSITION, chunkEndInBlock: '9' }),
    ]) {
      expect(parseHostMessage(JSON.stringify(message))).toBeNull();
    }
  });
});

describe('reader page', () => {
  it('does nothing without the host object', () => {
    expect(() => startReader(window)).not.toThrow();
  });

  it('says ready, then reports the chunks of a loaded text without the title', () => {
    const { sent, send } = openReader();
    expect(sent).toEqual([{ type: 'ready' }]);
    send(loadText('Hello there.\n\nSecond one.'));
    expect(sent[1].type).toBe('document');
    expect(sent[1].documentId).toBe('d1');
    expect(sent[1].chunks.map((c: any) => c.text)).toEqual(['Hello there.', 'Second one.']);
    expect(sent[1].totalChars).toBe(23);
  });

  it('gives the same blocks and chunks when the same text is loaded again', () => {
    const { sent, send } = openReader();
    send(loadText('Hello there.\n\nSecond one.'));
    send(loadText('Hello there.\n\nSecond one.'));
    expect(sent[2]).toEqual(sent[1]);
    expect(paragraphs()).toHaveLength(2);
  });

  it('reports whitespace-only text as empty', () => {
    const { sent, send } = openReader();
    send(loadText('  \n\n\t '));
    expect(sent[1]).toEqual({ type: 'empty', documentId: 'd1' });
  });

  it('reports an extractor exception without quoting the text', () => {
    const { sent, send } = openReader();
    vi.spyOn(extractor, 'extractPageDocumentFromRoot').mockImplementation(() => {
      throw new RangeError('bad input: secret words');
    });
    send(loadText('secret words'));
    expect(sent[1]).toEqual({ type: 'failed', documentId: 'd1', reason: 'RangeError' });
  });

  it('ignores a malformed message', () => {
    const { sent, send } = openReader();
    send({ type: 'load-text' });
    expect(sent).toHaveLength(1);
  });

  it('highlights only for the current document, and clears', () => {
    const rect = { left: 0, top: 0, width: 10, height: 10 };
    (Range.prototype as any).getClientRects = () => [rect];
    const overlayBoxes = () => document.getElementById(OVERLAY_HOST_ID)?.childElementCount ?? 0;
    const { send } = openReader();
    send(loadText('Hello there.'));

    send({ type: 'sync', documentId: 'other', position: POSITION });
    expect(overlayBoxes()).toBe(0);
    send({ type: 'sync', documentId: 'd1', position: POSITION });
    expect(overlayBoxes()).toBeGreaterThan(0);
    send({ type: 'clear' });
    expect(overlayBoxes()).toBe(0);
  });

  it('destroys the previous highlighter on a new load', () => {
    const destroy = vi.spyOn(DualLayerHighlighter.prototype, 'destroy');
    const { send } = openReader();
    send(loadText('Hello there.'));
    expect(destroy).not.toHaveBeenCalled();
    send(loadText('Another.', { documentId: 'd2' }));
    expect(destroy).toHaveBeenCalledTimes(1);
  });

  it('opens another document at its top, but keeps the place when reloading one', () => {
    const { send } = openReader();
    send(loadText('Hello there.'));
    document.documentElement.scrollTop = 300;
    send(loadText('Hello there.'));
    expect(document.documentElement.scrollTop).toBe(300);
    send(loadText('Other text.', { documentId: 'd2' }));
    expect(document.documentElement.scrollTop).toBe(0);
  });

  it('reports follow changes, and resets them for a new document', () => {
    const { sent, send } = openReader();
    send(loadText('Hello there.'));
    window.dispatchEvent(new Event('wheel'));
    expect(sent.at(-1)).toEqual({ type: 'follow-changed', following: false });
    send({ type: 'resume-follow' });
    expect(sent.at(-1)).toEqual({ type: 'follow-changed', following: true });

    window.dispatchEvent(new Event('wheel'));
    send(loadText('Another.', { documentId: 'd2' }));
    expect(sent.at(-2)).toEqual({ type: 'follow-changed', following: true });
  });
});

describe('taps', () => {
  beforeEach(() => layOut());

  /** Loads one paragraph and returns a tap on it that yields the character sent, or null. */
  function openParagraph(text: string) {
    const { sent, send } = openReader();
    send(loadText(text));
    const p = paragraphs()[0];
    return (offset: number, x?: number, y?: number): number | null => {
      const before = sent.length;
      tap(p, p.firstChild!, offset, x, y);
      return sent.length > before ? sent.at(-1).charInBlock : null;
    };
  }

  it('sends nothing for blank space inside a paragraph', () => {
    const tapAt = openParagraph('Hello world');
    expect(tapAt(11, 300)).toBeNull(); // far right of the line
    expect(tapAt(4, 42, 60)).toBeNull(); // well below it
  });

  it('allows for the space between lines', () => {
    const tapAt = openParagraph('Hello world');
    paragraphs()[0].style.lineHeight = '30px';
    expect(tapAt(4, 42, 24)).toBe(4);
    expect(tapAt(4, 42, 26)).toBeNull();
  });

  it('reports the character under the finger on either half of it', () => {
    const tapAt = openParagraph('Hello world');
    expect(tapAt(4, 42)).toBe(4);
    expect(tapAt(5, 48)).toBe(4); // right half of "o": the caret is after it
    expect(tapAt(11, 108)).toBe(10); // right half of the last letter
  });

  it('handles the last and first characters of a wrapped line', () => {
    layOut(6); // "Hello " / "world"
    const tapAt = openParagraph('Hello world');
    paragraphs()[0].style.lineHeight = '30px';
    expect(tapAt(5, 48, 10)).toBe(4); // right half of "o", end of line one
    expect(tapAt(6, 2, 40)).toBe(6); // left half of "w", start of line two
    expect(tapAt(7, 8, 40)).toBe(6); // right half of "w"
  });

  it('handles characters made of several UTF-16 units', () => {
    const tapAt = openParagraph('Hi 👍 👩‍🚀.');
    expect(tapAt(3, 32)).toBe(3);
    expect(tapAt(5, 48)).toBe(3); // right half of the thumb
    expect(tapAt(6, 62)).toBe(6);
    expect(tapAt(11, 108)).toBe(6); // right half of the astronaut
  });

  it('reports the block and character tapped inside a paragraph', () => {
    const { sent, send } = openReader();
    send(loadText('Hello there.\n\nSecond one.'));
    const second = paragraphs()[1];
    tap(second, second.firstChild!, 7);
    expect(sent.at(-1)).toEqual({ type: 'tap', documentId: 'd1', blockId: 'blk-1', charInBlock: 7 });
  });

  it('moves a tap on unspoken characters to the next spoken one, else the last', () => {
    const { sent, send } = openReader();
    send(
      loadText('One   two (aside) three (end)', {
        skipRules: { ...NO_SKIPS, skipParentheses: true },
      })
    );
    const p = paragraphs()[0];
    // Spoken text: "One two three"
    tap(p, p.firstChild!, 5); // inside the run of spaces
    expect(sent.at(-1).charInBlock).toBe(4);
    tap(p, p.firstChild!, 12); // inside "(aside)"
    expect(sent.at(-1).charInBlock).toBe(8);
    tap(p, p.firstChild!, 26); // inside "(end)"
    expect(sent.at(-1).charInBlock).toBe(12);
  });

  it('sends nothing for the title, blank space or a text selection', () => {
    const { sent, send } = openReader();
    send(loadText('Hello there.'));
    const title = document.querySelector('h1')!;
    const p = paragraphs()[0];
    tap(title, title.firstChild!, 1);
    tap(document.body, p.firstChild!, 1);
    window.getSelection()!.selectAllChildren(p);
    tap(p, p.firstChild!, 1);
    expect(sent.filter((m) => m.type === 'tap')).toEqual([]);
  });
});
