import type { SkipRules } from '../../shared/types';

/** A DOM text node, or anything else that holds text. */
export interface TextSource {
  nodeValue: string | null;
}

export interface CharAnchor<T extends TextSource = Text> {
  node: T;
  offset: number;
}

export interface SpokenTextMap<T extends TextSource = Text> {
  spokenText: string;
  /** Parallel to spokenText: anchors[i] maps spokenText[i] -> live DOM Text node + offset */
  anchors: CharAnchor<T>[];
}

interface RawCharEntry<T> {
  ch: string;
  node: T;
  offset: number;
}

const CITATION_REGEX = /\[(?:\d+(?:\s*[,–\-]\s*\d+)*|citation needed|note \d+)\]/gi;
const URL_REGEX = /\b(?:https?:\/\/|www\.)[^\s<>()]+/gi;
const PARENS_REGEX = /\([^()]{1,180}\)/g;

/**
 * Normalizes a sequence of live DOM Text nodes into clean spoken text while
 * maintaining a lossless character-to-DOM-node anchor array, even after
 * applying skip rules (citations, URLs, parentheticals).
 */
export function buildSpokenTextMap<T extends TextSource = Text>(
  textNodes: T[],
  skipRules: SkipRules
): SpokenTextMap<T> {
  const normalized: RawCharEntry<T>[] = [];
  let prevWasSpace = true;

  for (const node of textNodes) {
    const val = node.nodeValue ?? '';
    for (let i = 0; i < val.length; i++) {
      const ch = val[i];
      if (/\s/.test(ch)) {
        if (!prevWasSpace) {
          normalized.push({ ch: ' ', node, offset: i });
          prevWasSpace = true;
        }
      } else {
        normalized.push({ ch, node, offset: i });
        prevWasSpace = false;
      }
    }
    // Separate adjacent element-boundary text nodes safely if needed
    if (val.length > 0 && !prevWasSpace) {
      // Only keep actual whitespace from DOM; inline elements like <b>foo</b>bar stay joined
    }
  }

  // Trim trailing space
  while (normalized.length > 0 && normalized[normalized.length - 1].ch === ' ') {
    normalized.pop();
  }

  if (normalized.length === 0) {
    return { spokenText: '', anchors: [] };
  }

  const rawText = normalized.map((e) => e.ch).join('');
  const keep = new Uint8Array(normalized.length);
  keep.fill(1);

  const maskPattern = (rx: RegExp) => {
    rx.lastIndex = 0;
    let m: RegExpExecArray | null;
    while ((m = rx.exec(rawText)) !== null) {
      if (m[0].length === 0) {
        rx.lastIndex++;
        continue;
      }
      for (let i = m.index; i < m.index + m[0].length && i < keep.length; i++) {
        keep[i] = 0;
      }
    }
  };

  if (skipRules.skipCitations) {
    maskPattern(CITATION_REGEX);
  }
  if (skipRules.skipUrls) {
    maskPattern(URL_REGEX);
  }
  if (skipRules.skipParentheses) {
    maskPattern(PARENS_REGEX);
  }

  // Rebuild spokenText + anchors, collapsing any double spaces introduced by removals
  const outChars: string[] = [];
  const outAnchors: CharAnchor<T>[] = [];
  let lastSpace = true;

  for (let i = 0; i < normalized.length; i++) {
    if (!keep[i]) continue;
    const entry = normalized[i];
    if (entry.ch === ' ') {
      if (lastSpace) continue;
      lastSpace = true;
    } else {
      lastSpace = false;
    }
    outChars.push(entry.ch);
    outAnchors.push({ node: entry.node, offset: entry.offset });
  }

  // Remove space immediately before sentence punctuation if stripping left "word ."
  const finalChars: string[] = [];
  const finalAnchors: CharAnchor<T>[] = [];
  for (let i = 0; i < outChars.length; i++) {
    if (
      outChars[i] === ' ' &&
      i + 1 < outChars.length &&
      /^[.,;:!?]/.test(outChars[i + 1])
    ) {
      continue;
    }
    finalChars.push(outChars[i]);
    finalAnchors.push(outAnchors[i]);
  }

  while (finalChars.length > 0 && finalChars[finalChars.length - 1] === ' ') {
    finalChars.pop();
    finalAnchors.pop();
  }

  return {
    spokenText: finalChars.join(''),
    anchors: finalAnchors,
  };
}

/**
 * Resolves a [start, end) character span in `spokenText` back into a live DOM Range.
 */
export function createRangeFromSpokenOffsets(
  map: SpokenTextMap,
  start: number,
  end: number
): Range | null {
  if (map.anchors.length === 0) return null;
  const clampedStart = Math.max(0, Math.min(start, map.anchors.length - 1));
  const clampedEndIdx = Math.max(clampedStart, Math.min(end - 1, map.anchors.length - 1));

  const startAnchor = map.anchors[clampedStart];
  const endAnchor = map.anchors[clampedEndIdx];
  if (!startAnchor?.node?.isConnected || !endAnchor?.node?.isConnected) {
    return null;
  }

  const doc = startAnchor.node.ownerDocument;
  if (!doc) return null;

  try {
    const range = doc.createRange();
    const maxStart = startAnchor.node.nodeValue?.length ?? 0;
    const maxEnd = endAnchor.node.nodeValue?.length ?? 0;
    range.setStart(startAnchor.node, Math.min(startAnchor.offset, maxStart));
    range.setEnd(endAnchor.node, Math.min(endAnchor.offset + 1, maxEnd));
    return range;
  } catch {
    return null;
  }
}
