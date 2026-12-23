export interface SentenceSpan {
  index: number;
  /** Start offset within the parent block's spoken text */
  start: number;
  /** End offset within the parent block's spoken text */
  end: number;
  text: string;
}

export interface ReadingBlockMeta {
  id: string;
  /** Spoken text after applying skip rules */
  spokenText: string;
  sentences: SentenceSpan[];
  /** Optional page number for PDF blocks (1-based) */
  pageNumber?: number;
  /** Optional tag hint (h1, p, li, etc.) */
  tagName?: string;
}

export interface SpeechChunk {
  chunkIndex: number;
  blockId: string;
  sentenceStartIndex: number;
  sentenceEndIndex: number;
  /** Character offset of this chunk's text inside ReadingBlockMeta.spokenText */
  blockCharOffset: number;
  text: string;
  pageNumber?: number;
}

export interface SkipRules {
  skipHeadersFooters: boolean;
  skipUrls: boolean;
  skipCitations: boolean;
  skipParentheses: boolean;
  skipCodeBlocks: boolean;
  skipTables: boolean;
}

export interface HighlightSettings {
  enabled: boolean;
  autoScroll: boolean;
  sentenceLightColor: string;
  wordLightColor: string;
  sentenceDarkColor: string;
  wordDarkColor: string;
  renderMode: 'auto' | 'overlay';
}

export interface ActiveSyncPosition {
  chunkIndex: number;
  blockId: string;
  sentenceIndex: number;
  sentenceEndIndex?: number;
  /** Offset relative to the active ReadingBlockMeta.spokenText */
  wordStartInBlock: number;
  wordEndInBlock: number;
  /** End offset of the active chunk inside ReadingBlockMeta.spokenText (used when provider lacks word marks) */
  chunkEndInBlock?: number;
  wordValue: string;
  currentTimeMs: number;
  durationMs: number;
  pageNumber?: number;
}
