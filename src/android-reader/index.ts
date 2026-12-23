import { extractPageDocumentFromRoot, type ExtractedDocument } from '../content/extractor';
import { DualLayerHighlighter } from '../content/highlighter';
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

export function startReader(win: Window & { readifyHost?: ReadifyHost }): void {
  const host = win.readifyHost;
  if (!host) return;

  const doc = win.document;
  let current: LoadedDocument | null = null;
  let following = true;

  const send = (message: ReaderMessage) => host.postMessage(JSON.stringify(message));
  const setFollowing = (value: boolean) => {
    following = value;
    send({ type: 'follow-changed', following });
  };

  function load(message: Extract<HostMessage, { type: 'load-text' }>): void {
    const { documentId } = message;
    current?.highlighter.destroy();
    current = null;
    if (!following) setFollowing(true);

    try {
      const root = renderText(doc, message.title, message.text);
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

    // The first spoken character at or after the caret, else the block's last.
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
