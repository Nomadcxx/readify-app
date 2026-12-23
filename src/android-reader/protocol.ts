import type {
  ActiveSyncPosition,
  HighlightSettings,
  SkipRules,
  SpeechChunk,
} from '../shared/types';
import { isBlockKind, type Article, type ArticleBlock, type TextRun } from './article';

export type HostMessage =
  | {
      type: 'load-text';
      documentId: string;
      title: string;
      text: string;
      skipRules: SkipRules;
      highlight: HighlightSettings;
    }
  | {
      type: 'load-article';
      documentId: string;
      article: Article;
      skipRules: SkipRules;
      highlight: HighlightSettings;
    }
  | {
      type: 'load-pdf';
      documentId: string;
      /** Where the app serves the file, on this page's own origin. */
      path: string;
      skipRules: SkipRules;
      highlight: HighlightSettings;
    }
  | { type: 'sync'; documentId: string; position: ActiveSyncPosition }
  | { type: 'clear' }
  | { type: 'resume-follow' };

export type ReaderMessage =
  | { type: 'ready' }
  | {
      type: 'document';
      documentId: string;
      chunks: SpeechChunk[];
      totalChars: number;
      /** Only for a PDF. */
      title?: string;
      silentPages?: number;
    }
  | { type: 'empty'; documentId: string }
  | { type: 'failed'; documentId: string; reason: string }
  | { type: 'tap'; documentId: string; blockId: string; charInBlock: number }
  | { type: 'follow-changed'; following: boolean };

type Check = (value: unknown) => boolean;

const isString: Check = (value) => typeof value === 'string';
const isNumber: Check = (value) => Number.isFinite(value);
const isBoolean: Check = (value) => typeof value === 'boolean';
const optionalBoolean: Check = (value) => value === undefined || isBoolean(value);
const optionalNumber: Check = (value) => value === undefined || isNumber(value);

/** An object whose every listed field passes its check. */
function shape<T>(fields: Record<keyof T, Check>): Check {
  return (value) =>
    typeof value === 'object' &&
    value !== null &&
    Object.entries<Check>(fields).every(([key, check]) =>
      check((value as Record<string, unknown>)[key])
    );
}

const isSkipRules = shape<SkipRules>({
  skipHeadersFooters: isBoolean,
  skipUrls: isBoolean,
  skipCitations: isBoolean,
  skipParentheses: isBoolean,
  skipCodeBlocks: isBoolean,
  skipTables: isBoolean,
});

const isHighlightSettings = shape<HighlightSettings>({
  enabled: isBoolean,
  autoScroll: isBoolean,
  sentenceLightColor: isString,
  wordLightColor: isString,
  sentenceDarkColor: isString,
  wordDarkColor: isString,
  renderMode: (value) => value === 'auto' || value === 'overlay',
});

const isPosition = shape<ActiveSyncPosition>({
  chunkIndex: isNumber,
  blockId: isString,
  sentenceIndex: isNumber,
  sentenceEndIndex: optionalNumber,
  wordStartInBlock: isNumber,
  wordEndInBlock: isNumber,
  chunkEndInBlock: optionalNumber,
  wordValue: isString,
  currentTimeMs: isNumber,
  durationMs: isNumber,
  pageNumber: optionalNumber,
});

const listOf =
  (check: Check): Check =>
  (value) =>
    Array.isArray(value) && value.every(check);

const isArticle = shape<Article>({
  title: isString,
  site: isString,
  byline: isString,
  lang: isString,
  blocks: listOf(
    shape<ArticleBlock>({
      kind: isBlockKind,
      runs: listOf(shape<TextRun>({ text: isString, strong: optionalBoolean, em: optionalBoolean })),
    })
  ),
});

const HOST_MESSAGES: Record<HostMessage['type'], Check> = {
  'load-text': shape({
    documentId: isString,
    title: isString,
    text: isString,
    skipRules: isSkipRules,
    highlight: isHighlightSettings,
  }),
  'load-article': shape({
    documentId: isString,
    article: isArticle,
    skipRules: isSkipRules,
    highlight: isHighlightSettings,
  }),
  'load-pdf': shape({
    documentId: isString,
    path: (value) => typeof value === 'string' && /^\/pdfs\/[\w-]+\.pdf$/.test(value),
    skipRules: isSkipRules,
    highlight: isHighlightSettings,
  }),
  sync: shape({ documentId: isString, position: isPosition }),
  clear: () => true,
  'resume-follow': () => true,
};

export function parseHostMessage(raw: string): HostMessage | null {
  try {
    const message = JSON.parse(raw);
    const type: unknown = message?.type;
    if (typeof type !== 'string' || !Object.hasOwn(HOST_MESSAGES, type)) return null;
    return HOST_MESSAGES[type as HostMessage['type']](message) ? message : null;
  } catch {
    return null;
  }
}
