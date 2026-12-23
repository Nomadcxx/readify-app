import { buildSpeechChunks, splitIntoSentences } from '../content/extractor/segmenter';
import { buildSpokenTextMap, type SpokenTextMap } from '../content/extractor/skip-rules';
import type { ReadingBlockMeta, SkipRules, SpeechChunk } from '../shared/types';

/** One piece of text as a PDF places it, in points from the top left of its page. */
export interface PdfItem {
  text: string;
  x: number;
  /** The line the letters stand on. */
  baseline: number;
  width: number;
  /** The font's size. */
  size: number;
  isRtl?: boolean;
  /** Generic family, to estimate where each letter is. */
  family?: string;
}

export interface PdfPage {
  width: number;
  height: number;
  /** Upright text only. */
  items: PdfItem[];
}

/** Text of one item, in the shape that skip rules work on. */
export interface PdfPiece {
  nodeValue: string;
  page: number;
  item: PdfItem;
}

export interface PdfBlock extends ReadingBlockMeta {
  pageNumber: number;
  textMap: SpokenTextMap<PdfPiece>;
}

export interface PdfText {
  blocks: PdfBlock[];
  blocksById: Map<string, PdfBlock>;
  chunks: SpeechChunk[];
  totalChars: number;
  /** Pages with nothing to read, which are usually scans. */
  silentPages: number;
  /** The largest text near the top of the first page, or "". */
  heading: string;
}

/** Text on one baseline without a gap wide enough to be between columns. */
interface Line {
  page: number;
  items: PdfItem[];
  x: number;
  right: number;
  baseline: number;
  size: number;
}

/** Lines that are read straight on, such as one column. */
type Flow = Line[];

interface Paragraph {
  lines: Line[];
  size: number;
  page: number;
  /** The edges of the column it is in. */
  left: number;
  right: number;
}

/** Wider than between words, narrower than between columns. In font sizes. */
const COLUMN_GAP = 0.8;
const MIN_COLUMN_LINES = 4;
const MIN_COLUMN_CHARS = 12;

const median = (values: number[]) =>
  values.length === 0 ? 0 : [...values].sort((a, b) => a - b)[values.length >> 1];

const chars = (line: Line) => line.items.reduce((sum, item) => sum + item.text.trim().length, 0);

function makeLine(page: number, items: PdfItem[]): Line {
  const main = items.reduce((a, b) => (b.size > a.size ? b : a));
  return {
    page,
    items,
    x: Math.min(...items.map((i) => i.x)),
    right: Math.max(...items.map((i) => i.x + i.width)),
    baseline: main.baseline,
    size: main.size,
  };
}

/** Puts what stands on one baseline together, then cuts it at wide gaps. */
function findLines(items: PdfItem[], page: number): Line[] {
  const rows: PdfItem[][] = [];
  for (const item of items.filter((i) => i.text.trim()).sort((a, b) => a.baseline - b.baseline)) {
    const row = rows.at(-1);
    // Raised and lowered figures belong to the row they hang on.
    const near = row?.some(
      (other) => Math.abs(other.baseline - item.baseline) <= 0.45 * Math.max(other.size, item.size)
    );
    if (row && near) row.push(item);
    else rows.push([item]);
  }

  return rows.flatMap((row) => {
    row.sort((a, b) => a.x - b.x);
    const parts: PdfItem[][] = [];
    let right = -Infinity;
    for (const item of row) {
      const part = parts.at(-1);
      if (part && item.x - right <= COLUMN_GAP * Math.max(item.size, part.at(-1)!.size)) part.push(item);
      else parts.push([item]);
      right = Math.max(right, item.x + item.width);
    }
    return parts.map((part) => makeLine(page, part));
  });
}

/** The text between two lines that reach across the page. */
interface Band {
  left: Line[];
  right: Line[];
}

function isColumn(lines: Line[]): boolean {
  // Columns of figures in a table are narrow, and make no sense one after the other.
  return lines.length >= MIN_COLUMN_LINES && median(lines.map(chars)) >= MIN_COLUMN_CHARS;
}

function hasColumns({ left, right }: Band): boolean {
  if (!isColumn(left) || !isColumn(right)) return false;
  const top = Math.max(left[0].baseline, right[0].baseline);
  const bottom = Math.min(left.at(-1)!.baseline, right.at(-1)!.baseline);
  const shorter = Math.min(
    left.at(-1)!.baseline - left[0].baseline,
    right.at(-1)!.baseline - right[0].baseline
  );
  return bottom - top >= shorter / 2;
}

/** Cuts lines, which are sorted from the top, wherever one crosses `edge`. */
function cutAt(lines: Line[], edge: number): Array<Band | Line> {
  const parts: Array<Band | Line> = [];
  for (const line of lines) {
    if (line.x < edge - 1 && line.right > edge - 1) {
      parts.push(line);
      continue;
    }
    let band = parts.at(-1);
    if (!band || !('left' in band)) parts.push((band = { left: [], right: [] }));
    (line.x < edge - 1 ? band.left : band.right).push(line);
  }
  return parts;
}

/** Reading order: down one column, then the next, with full-width lines in between. */
function findFlows(lines: Line[]): Flow[] {
  const sorted = [...lines].sort((a, b) => a.baseline - b.baseline || a.x - b.x);
  // A second column starts where several lines do.
  const starts = new Map<number, number>();
  for (const line of sorted) starts.set(Math.round(line.x), (starts.get(Math.round(line.x)) ?? 0) + 1);
  const leftmost = Math.min(...sorted.map((l) => l.x));

  let best: Array<Band | Line> | null = null;
  let bestCount = 0;
  for (const [edge, count] of starts) {
    if (count < MIN_COLUMN_LINES - 1 || edge - leftmost < 40) continue;
    const parts = cutAt(sorted, edge);
    const inColumns = parts.reduce(
      (sum, part) => sum + ('left' in part && hasColumns(part) ? part.left.length + part.right.length : 0),
      0
    );
    if (inColumns > bestCount) [best, bestCount] = [parts, inColumns];
  }
  if (!best) return [joinRows(sorted)];

  const flows: Flow[] = [];
  let plain: Line[] = [];
  const flush = () => {
    if (plain.length > 0) flows.push(...findFlows(plain));
    plain = [];
  };
  for (const part of best) {
    if (!('left' in part)) plain.push(part);
    else if (!hasColumns(part)) plain.push(...part.left, ...part.right);
    else {
      flush();
      flows.push(...findFlows(part.left), ...findFlows(part.right));
    }
  }
  flush();
  return flows;
}

/** Without columns, what is on one row is read across, as in a table. */
function joinRows(lines: Line[]): Flow {
  const rows: Line[][] = [];
  for (const line of lines) {
    const row = rows.at(-1);
    if (row && Math.abs(row[0].baseline - line.baseline) <= 0.45 * Math.max(row[0].size, line.size)) row.push(line);
    else rows.push([line]);
  }
  return rows.map((row) =>
    row.length === 1 ? row[0] : makeLine(row[0].page, row.sort((a, b) => a.x - b.x).flatMap((l) => l.items))
  );
}

const plainText = (line: Line) => line.items.map((i) => i.text).join(' ').replace(/\s+/g, ' ').trim();
const ENDS_SENTENCE = /[.!?:;…。！？]["'”’)\]]*$/u;
const BULLET = /^(?:[•▪‣◦●■–*]|-\s)/u;
const NUMBERED = /^(?:\(?\d{1,3}[.)]\s|\[\d+\])/u;
const isListItem = (text: string) => BULLET.test(text) || NUMBERED.test(text);

function findParagraphs(flow: Flow): Paragraph[] {
  const left = Math.min(...flow.map((l) => l.x));
  const right = Math.max(...flow.map((l) => l.right));
  const steps = flow.slice(1).map((line, i) => line.baseline - flow[i].baseline);
  const usual = median(steps.filter((step) => step > 0));
  const paragraphs: Paragraph[] = [];

  flow.forEach((line, i) => {
    const paragraph = paragraphs.at(-1);
    const before = flow[i - 1];
    const indent = 0.8 * line.size;
    const startsNew = () => {
      if (!paragraph || !before) return true;
      if (Math.abs(line.size - before.size) > 0.12 * before.size) return true;
      if (line.baseline - before.baseline > Math.max(1.35 * usual, 1.1 * line.size)) return true;
      if (BULLET.test(plainText(line))) return true;
      const hasEnded = ENDS_SENTENCE.test(plainText(before));
      // A line in the middle of a sentence can also start with a number.
      if (NUMBERED.test(plainText(line)) && (hasEnded || isListItem(plainText(paragraph.lines[0])))) return true;
      // The last line of a paragraph is often short.
      if (before.right < right - 0.12 * (right - left) && hasEnded) return true;
      // An indented first line. If the next line is indented too, this is the rest of a list item.
      const next = flow[i + 1];
      if (hasEnded && line.x > before.x + indent && (!next || next.x < line.x - indent / 2)) return true;
      // The next item after one whose later lines are indented.
      return paragraph.lines.length > 1 && before.x > line.x + indent;
    };
    if (startsNew()) paragraphs.push({ lines: [line], size: line.size, page: line.page, left, right });
    else paragraph!.lines.push(line);
  });
  return paragraphs;
}

/** Whether the text of `before` runs on in `after`, in another column or on another page. */
function runsOn(before: Paragraph, after: Paragraph): boolean {
  const last = before.lines.at(-1)!;
  const end = plainText(last);
  const start = plainText(after.lines[0]);
  if (Math.abs(before.size - after.size) > 0.08 * before.size) return false;
  if (ENDS_SENTENCE.test(end) || isListItem(start)) return false;
  // A label in a drawing.
  if (after.lines.length === 1 && start.length < 15 && !ENDS_SENTENCE.test(start)) return false;
  // Text across the page is not the rest of a column.
  if (after.right - after.left > 1.4 * (before.right - before.left)) return false;
  if (/^\p{Ll}/u.test(start)) return true;
  const isFull = last.right > before.right - 0.12 * (before.right - before.left);
  return isFull && before.lines.length > 1;
}

const EDGE = 0.15;
const PAGE_NUMBER = /^(?:page\s*)?(?:#+|[ivxlc]{1,7})(?:\s*(?:of|\/)\s*#+)?$/;
const normalised = (line: Line) => plainText(line).toLowerCase().replace(/\d+/g, '#').replace(/^[-–—\s]+|[-–—\s]+$/g, '');

/** Drops page numbers and repeated lines at the top or bottom, if they stand apart from the text. */
function withoutHeaders(pages: PdfPage[], linesByPage: Line[][]): Line[][] {
  // From the edge of the page inwards.
  const rowsByPage = linesByPage.map((lines) => {
    const rows = joinRows([...lines].sort((a, b) => a.baseline - b.baseline || a.x - b.x));
    return { top: rows, bottom: [...rows].reverse() };
  });
  const isAtEdge = (p: number, side: 'top' | 'bottom', line: Line) =>
    (side === 'top' ? line.baseline : pages[p].height - line.baseline) < pages[p].height * EDGE;

  return linesByPage.map((lines, p) => {
    const dropped = new Set<PdfItem>();
    for (const side of ['top', 'bottom'] as const) {
      const rows = rowsByPage[p][side];
      let count = 0;
      for (const [i, line] of rows.slice(0, 3).entries()) {
        const text = normalised(line);
        const isRepeated = [p - 2, p - 1, p + 1, p + 2].some((other) =>
          rowsByPage[other]?.[side]
            .slice(0, 3)
            .some((l) => normalised(l) === text && Math.abs(l.baseline - line.baseline) < line.size)
        );
        if (!isAtEdge(p, side, line) || (!isRepeated && !PAGE_NUMBER.test(text))) break;
        const next = rows[i + 1];
        // Pages of a form or a list can start alike without a header.
        const standsApart = next
          ? Math.abs(next.baseline - line.baseline) > 1.6 * Math.max(line.size, next.size)
          : i === 0;
        if (standsApart) count = i + 1;
      }
      rows.slice(0, count).forEach((line) => line.items.forEach((item) => dropped.add(item)));
    }
    return lines.filter((line) => !line.items.some((item) => dropped.has(item)));
  });
}

/** A raised number or sign after a word, which points to a note. After a figure or a lone letter it is a power. */
function isNoteMark(item: PdfItem, before: PdfItem | undefined, line: Line): boolean {
  return (
    before !== undefined &&
    /^\s*(?:\d{1,3}(?:\s*[,–-]\s*\d{1,3})*|[*∗†‡§¶]+)\s*$/u.test(item.text) &&
    item.size < 0.8 * line.size &&
    line.baseline - item.baseline > 0.2 * line.size &&
    /(?:\p{L}{2}|[.,;:)\]”"])\s*$/u.test(before.text)
  );
}

const HYPHEN = /[-‐\u00ad]$/u;

function makePieces(paragraph: Paragraph, words: Set<string>, skipsNotes: boolean): PdfPiece[] {
  const pieces: PdfPiece[] = [];
  for (const line of paragraph.lines) {
    const isRtl = line.items.filter((i) => i.isRtl).length * 2 > line.items.length;
    const ordered = isRtl ? [...line.items].reverse() : line.items;
    const items = ordered.filter((item, i) => !skipsNotes || !isNoteMark(item, ordered[i - 1], line));
    items.forEach((item, i) => {
      const before = pieces.at(-1);
      if (before) {
        const text = before.nodeValue;
        if (i === 0 && HYPHEN.test(text) && /^\p{Ll}/u.test(item.text)) {
          const start = /[\p{L}\p{N}]+$/u.exec(text.slice(0, -1))?.[0] ?? '';
          const end = /^[\p{L}\p{N}]+/u.exec(item.text)?.[0] ?? '';
          // "well-known" keeps its hyphen if the text writes it that way elsewhere.
          if (!words.has(`${start}-${end}`.toLowerCase())) before.nodeValue = text.slice(0, -1);
        } else {
          const gap = isRtl
            ? before.item.x - (item.x + item.width)
            : item.x - (before.item.x + before.item.width);
          if (i === 0 || gap > 0.12 * item.size) pieces.push({ ...before, nodeValue: ' ', item: before.item });
        }
      }
      pieces.push({ nodeValue: item.text, page: line.page, item });
    });
  }
  return pieces;
}

function findHeading(paragraphs: Paragraph[], page: PdfPage, usual: number): string {
  const candidates = paragraphs.filter(
    (p) => p.page === 1 && p.size > 1.2 * usual && p.lines[0].baseline < page.height * 0.6
  );
  const largest = Math.max(...candidates.map((p) => p.size));
  // A title over several lines can be several paragraphs.
  const lines = candidates.filter((p) => p.size > 0.95 * largest).flatMap((p) => p.lines);
  const text = lines.map(plainText).join(' ');
  return text.length >= 4 && text.length <= 200 && /\p{L}{2}/u.test(text) ? text : '';
}

/** Finds what to read aloud, in order, and where on the pages each character is. */
export function extractPdfText(pages: PdfPage[], skipRules: SkipRules, locale?: string): PdfText {
  let lines = pages.map((page, i) => findLines(page.items, i + 1));
  const silentPages = lines.filter((l) => l.length === 0).length;
  if (skipRules.skipHeadersFooters) lines = withoutHeaders(pages, lines);

  const sizes = new Map<number, number>();
  for (const line of lines.flat()) {
    const size = Math.round(line.size * 2) / 2;
    sizes.set(size, (sizes.get(size) ?? 0) + chars(line));
  }
  const usual = [...sizes].sort((a, b) => b[1] - a[1])[0]?.[0] ?? 0;

  const paragraphs: Paragraph[] = [];
  /** The last body text, which a footnote or caption can separate from its other half. */
  let body: Paragraph | null = null;
  for (const flow of lines.flatMap((l) => (l.length > 0 ? findFlows(l) : []))) {
    let open: Paragraph | null = body;
    findParagraphs(flow).forEach((paragraph, i) => {
      // A picture at the top of a column can come before the rest of the sentence.
      if (open && runsOn(open, paragraph) && (i === 0 || /^\p{Ll}/u.test(plainText(paragraph.lines[0])))) {
        open.lines.push(...paragraph.lines);
        open.right = paragraph.right;
        open.left = paragraph.left;
        body = open;
        open = null;
        return;
      }
      paragraphs.push(paragraph);
      if (Math.abs(paragraph.size - usual) <= 0.08 * usual) body = paragraph;
    });
  }

  const words = new Set<string>();
  for (const line of lines.flat()) {
    for (const word of plainText(line).toLowerCase().matchAll(/[\p{L}\p{N}]+-[\p{L}\p{N}]+/gu)) words.add(word[0]);
  }

  const blocks: PdfBlock[] = [];
  const counts = new Map<number, number>();
  for (const paragraph of paragraphs) {
    const index = counts.get(paragraph.page) ?? 0;
    counts.set(paragraph.page, index + 1);
    const textMap = buildSpokenTextMap(makePieces(paragraph, words, skipRules.skipCitations), skipRules);
    const { spokenText } = textMap;
    if (spokenText.length < 2 || !/[\p{L}\p{N}]/u.test(spokenText)) continue;
    blocks.push({
      id: `pdf-p${paragraph.page}-b${index}`,
      spokenText,
      sentences: splitIntoSentences(spokenText, locale),
      textMap,
      pageNumber: paragraph.page,
    });
  }

  const chunks = buildSpeechChunks(blocks, { locale });
  return {
    blocks,
    blocksById: new Map(blocks.map((b) => [b.id, b])),
    chunks,
    totalChars: chunks.reduce((sum, c) => sum + c.text.length, 0),
    silentPages,
    heading: pages.length > 0 ? findHeading(paragraphs, pages[0], usual) : '',
  };
}
