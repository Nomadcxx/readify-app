import { extractPageDocumentFromRoot, type ExtractedDocument } from '../content/extractor';
import { DualLayerHighlighter } from '../content/highlighter';
import { renderArticle } from './article';
import type { ActiveSyncPosition } from '../shared/types';
import { parseHostMessage, type HostMessage, type ReaderMessage } from './protocol';
import { renderText } from './text-document';

/** Injected by the app's WebMessageListener; absent in any other browser. */
interface ReadifyHost {
  postMessage(message: string): void;
  onmessage: ((event: MessageEvent<string>) => void) | null;
}

interface Place {
  blockId: string;
  charInBlock: number;
}

interface LoadedDocument {
  id: string;
  sync(position: ActiveSyncPosition): void;
  clear(): void;
  resumeFollow(): void;
  destroy(): void;
  /** What was touched, or null for blank space. */
  placeAt(event: MouseEvent): Place | null;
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

/** The first spoken character at or after the touched one, else the block's last. */
function placeInText(win: Window, extracted: ExtractedDocument, event: MouseEvent): Place | null {
  const target = event.target as Node;
  const block = extracted.blocks.find((b) => b.element.contains(target));
  const caret = block && win.document.caretRangeFromPoint(event.clientX, event.clientY);
  if (!caret || !block.element.contains(caret.startContainer)) return null;
  const lineHeight = parseFloat(win.getComputedStyle(block.element).lineHeight) || 0;
  const offset = touchedOffset(caret, event.clientX, event.clientY, lineHeight);
  if (offset === null) return null;
  caret.setStart(caret.startContainer, offset);
  caret.collapse(true);

  const { anchors } = block.textMap;
  const next = anchors.findIndex((a) => caret.comparePoint(a.node, a.offset) >= 0);
  return { blockId: block.id, charInBlock: next === -1 ? anchors.length - 1 : next };
}

export function startReader(win: Window & { readifyHost?: ReadifyHost }): void {
  const host = win.readifyHost;
  if (!host) return;

  const doc = win.document;
  let current: LoadedDocument | null = null;
  let following = true;
  let shownId: string | null = null;
  /** Counts loads, so that a slow one gives way to the next. */
  let load = 0;

  const send = (message: ReaderMessage) => host.postMessage(JSON.stringify(message));
  const setFollowing = (value: boolean) => {
    following = value;
    send({ type: 'follow-changed', following });
  };
  // The error's message can quote the reading text, so only its name leaves the page.
  const fail = (documentId: string, error: unknown) =>
    send({ type: 'failed', documentId, reason: error instanceof Error ? error.name : 'Error' });

  function startLoading(documentId: string): void {
    load++;
    current?.destroy();
    current = null;
    if (!following) setFollowing(true);
    if (documentId !== shownId) doc.documentElement.scrollTop = 0;
    shownId = documentId;
  }

  function loadText(message: Extract<HostMessage, { type: 'load-text' | 'load-article' }>): void {
    const { documentId } = message;
    startLoading(documentId);
    try {
      const root =
        message.type === 'load-article'
          ? renderArticle(doc, message.article)
          : renderText(doc, message.title, message.text);
      const extracted = extractPageDocumentFromRoot(doc, root, message.skipRules);
      const { chunks, totalChars } = extracted;
      if (chunks.length === 0) {
        send({ type: 'empty', documentId });
        return;
      }
      const highlighter = new DualLayerHighlighter(doc, message.highlight, setFollowing);
      current = {
        id: documentId,
        sync: (position) => highlighter.highlightSync(extracted, position),
        clear: () => highlighter.clear(),
        resumeFollow: () => highlighter.resumeFollow(),
        destroy: () => highlighter.destroy(),
        placeAt: (event) => placeInText(win, extracted, event),
      };
      send({ type: 'document', documentId, chunks, totalChars });
    } catch (error) {
      fail(documentId, error);
    }
  }

  async function loadPdf(message: Extract<HostMessage, { type: 'load-pdf' }>): Promise<void> {
    const { documentId } = message;
    startLoading(documentId);
    const turn = load;
    try {
      // Large, and only needed here.
      const { PdfView } = await import('./pdf-view');
      const file = await fetch(message.path);
      if (!file.ok) throw new Error('No file');
      const view = await PdfView.open(await file.arrayBuffer(), message.highlight, setFollowing);
      if (turn !== load) return view.destroy();
      current = {
        id: documentId,
        sync: (position) => view.sync(position),
        clear: () => view.clear(),
        resumeFollow: () => view.resumeFollow(),
        destroy: () => view.destroy(),
        placeAt: (event) => view.placeAt(event.clientX, event.clientY),
      };
      const { chunks, totalChars, silentPages } = await view.read(message.skipRules);
      if (turn !== load) return;
      if (chunks.length === 0) send({ type: 'empty', documentId });
      else send({ type: 'document', documentId, chunks, totalChars, title: view.title, silentPages });
    } catch (error) {
      if (turn === load) fail(documentId, error);
    }
  }

  host.onmessage = (event) => {
    const message = parseHostMessage(event.data);
    switch (message?.type) {
      case 'load-text':
      case 'load-article':
        loadText(message);
        break;
      case 'load-pdf':
        void loadPdf(message);
        break;
      case 'sync':
        if (message.documentId === current?.id) current.sync(message.position);
        break;
      case 'clear':
        current?.clear();
        break;
      case 'resume-follow':
        current?.resumeFollow();
        break;
    }
  };

  doc.addEventListener('click', (event) => {
    if (!current || win.getSelection()?.isCollapsed === false) return;
    const place = current.placeAt(event);
    if (place) send({ type: 'tap', documentId: current.id, ...place });
  });

  send({ type: 'ready' });
}

startReader(window);
