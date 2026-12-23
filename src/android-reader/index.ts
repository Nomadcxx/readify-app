import { extractPageDocumentFromRoot, type ExtractedDocument } from '../content/extractor';
import { DualLayerHighlighter } from '../content/highlighter';
import { renderArticle } from './article';
import { parseHostMessage, type HostMessage, type ReaderMessage } from './protocol';
import { renderText } from './text-document';

/** Injected by the app's WebMessageListener; absent in any other browser. */
interface ReadifyHost {
  postMessage(message: string): void;
  onmessage: ((event: MessageEvent<string>) => void) | null;
}

interface LoadedDocument {
  id: string;
  extracted: ExtractedDocument;
  highlighter: DualLayerHighlighter;
}

/**
 * The offset of the character drawn at (x, y), on either side of the caret, or
 * null on blank space. A caret is a boundary between characters and is reported
 * for points far from any text, so only the characters' own boxes can tell.
 * Whole graphemes are measured: part of an emoji has no dependable box.
 */
function touchedOffset(caret: Range, x: number, y: number, lineHeight: number): number | null {
  const node = caret.startContainer;
  if (node.nodeType !== Node.TEXT_NODE) return null;
  const graphemes = new Intl.Segmenter(undefined, { granularity: 'grapheme' }).segment(
    (node as Text).data
  );
  const box = caret.cloneRange();

  for (const offset of [caret.startOffset - 1, caret.startOffset]) {
    const grapheme = graphemes.containing(offset);
    if (!grapheme) continue;
    box.setStart(node, grapheme.index);
    box.setEnd(node, grapheme.index + grapheme.segment.length);
    const touched = [...box.getClientRects()].some((rect) => {
      // Half the leading above and below, so the gap between wrapped lines counts.
      const slack = Math.max(0, lineHeight - rect.height) / 2;
      return (
        x >= rect.left && x <= rect.right && y >= rect.top - slack && y <= rect.bottom + slack
      );
    });
    if (touched) return grapheme.index;
  }
  return null;
}

export function startReader(win: Window & { readifyHost?: ReadifyHost }): void {
  const host = win.readifyHost;
  if (!host) return;

  const doc = win.document;
  let current: LoadedDocument | null = null;
  let following = true;
  let shownId: string | null = null;

  const send = (message: ReaderMessage) => host.postMessage(JSON.stringify(message));
  const setFollowing = (value: boolean) => {
    following = value;
    send({ type: 'follow-changed', following });
  };

  function load(message: Extract<HostMessage, { type: 'load-text' | 'load-article' }>): void {
    const { documentId } = message;
    current?.highlighter.destroy();
    current = null;
    if (!following) setFollowing(true);

    try {
      const root =
        message.type === 'load-article'
          ? renderArticle(doc, message.article)
          : renderText(doc, message.title, message.text);
      if (documentId !== shownId) doc.documentElement.scrollTop = 0;
      shownId = documentId;
      const extracted = extractPageDocumentFromRoot(doc, root, message.skipRules);
      const { chunks, totalChars } = extracted;
      if (chunks.length === 0) {
        send({ type: 'empty', documentId });
        return;
      }
      const highlighter = new DualLayerHighlighter(doc, message.highlight, setFollowing);
      current = { id: documentId, extracted, highlighter };
      send({ type: 'document', documentId, chunks, totalChars });
    } catch (error) {
      // The error's message can quote the reading text, so only its name leaves the page.
      send({ type: 'failed', documentId, reason: error instanceof Error ? error.name : 'Error' });
    }
  }

  host.onmessage = (event) => {
    const message = parseHostMessage(event.data);
    switch (message?.type) {
      case 'load-text':
      case 'load-article':
        load(message);
        break;
      case 'sync':
        if (message.documentId === current?.id) {
          current.highlighter.highlightSync(current.extracted, message.position);
        }
        break;
      case 'clear':
        current?.highlighter.clear();
        break;
      case 'resume-follow':
        current?.highlighter.resumeFollow();
        break;
    }
  };

  doc.addEventListener('click', (event) => {
    if (!current || win.getSelection()?.isCollapsed === false) return;
    const target = event.target as Node;
    const block = current.extracted.blocks.find((b) => b.element.contains(target));
    const caret = block && doc.caretRangeFromPoint(event.clientX, event.clientY);
    if (!caret || !block.element.contains(caret.startContainer)) return;
    const lineHeight = parseFloat(win.getComputedStyle(block.element).lineHeight) || 0;
    const offset = touchedOffset(caret, event.clientX, event.clientY, lineHeight);
    if (offset === null) return;
    caret.setStart(caret.startContainer, offset);
    caret.collapse(true);

    // The first spoken character at or after the touched one, else the block's last.
    const { anchors } = block.textMap;
    const next = anchors.findIndex((a) => caret.comparePoint(a.node, a.offset) >= 0);
    send({
      type: 'tap',
      documentId: current.id,
      blockId: block.id,
      charInBlock: next === -1 ? anchors.length - 1 : next,
    });
  });

  send({ type: 'ready' });
}

startReader(window);
