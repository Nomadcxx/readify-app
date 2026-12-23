import * as pdfjs from 'pdfjs-dist';
import type { PDFDocumentProxy, PDFPageProxy, RenderTask } from 'pdfjs-dist';
import type { TextItem } from 'pdfjs-dist/types/src/display/api';
import PdfWorker from 'pdfjs-dist/build/pdf.worker.min.mjs?worker';
import type { ActiveSyncPosition, HighlightSettings, SkipRules } from '../shared/types';
import { extractPdfText, type PdfBlock, type PdfItem, type PdfPage, type PdfText } from './pdf-text';

interface Sheet {
  proxy: PDFPageProxy;
  width: number;
  height: number;
  element: HTMLElement;
  marks: HTMLElement;
  canvas: HTMLCanvasElement | null;
  /** Pixels of the picture for each point of the page. */
  sharpness: number;
  drawing: RenderTask | null;
}

/** Phones run out of memory on larger pictures. */
const MAX_PIXELS = 12_000_000;
const MAX_ZOOM = 3;
/** How far from a line a finger may land, in screen pixels. */
const TOUCH_SLACK = 14;

/** Some files are titled by the program that made them. */
const NO_TITLE = /^(?:untitled|microsoft word|powerpoint|document\d*$|slide \d|title$)|\.(?:docx?|pdf|tex|dvi|indd|pptx?|qxd|rtf)$/i;

function readItems(items: Array<TextItem | object>, styles: Record<string, { fontFamily: string }>, transform: number[]): PdfItem[] {
  const found: PdfItem[] = [];
  for (const item of items) {
    if (!('str' in item) || !item.str.trim()) continue;
    const [a, b, c, d, x, baseline] = pdfjs.Util.transform(transform, item.transform);
    // Text up the side of a page is a stamp or a label.
    if (a <= 0 || Math.abs(b) > 0.1 * a) continue;
    found.push({
      text: item.str,
      x,
      baseline,
      width: item.width,
      size: Math.hypot(c, d),
      isRtl: item.dir === 'rtl',
      family: styles[item.fontName]?.fontFamily,
    });
  }
  return found;
}

/** Shows a PDF's own pages and marks what is being read on them. */
export class PdfView {
  text: PdfText | null = null;
  title = '';
  private sheets: Sheet[] = [];
  private readonly root: HTMLElement;
  private readonly measure = document.createElement('canvas').getContext('2d')!;
  private readonly nearby: IntersectionObserver;
  private readonly visible = new Set<Sheet>();
  private isFollowing = true;
  private last: ActiveSyncPosition | null = null;
  private lastScroll = 0;
  private resharpen = 0;

  private constructor(
    private readonly pdf: PDFDocumentProxy,
    private readonly highlight: HighlightSettings,
    private readonly onFollow: (isFollowing: boolean) => void
  ) {
    this.root = document.createElement('main');
    this.root.className = 'pdf';
    this.root.style.setProperty('--sentence', highlight.sentenceLightColor);
    this.root.style.setProperty('--word', highlight.wordLightColor);
    this.nearby = new IntersectionObserver((entries) => this.onNearby(entries), { rootMargin: '60% 0px' });
    addEventListener('touchmove', this.pauseFollowing, { passive: true });
    addEventListener('wheel', this.pauseFollowing, { passive: true });
    visualViewport?.addEventListener('resize', this.onZoom);
  }

  static async open(
    data: ArrayBuffer,
    highlight: HighlightSettings,
    onFollow: (isFollowing: boolean) => void
  ): Promise<PdfView> {
    const folder = (name: string) => new URL(`pdf/${name}/`, location.href).href;
    const worker = pdfjs.PDFWorker.create({ port: new PdfWorker() });
    const task = pdfjs.getDocument({
      data,
      worker,
      cMapUrl: folder('cmaps'),
      cMapPacked: true,
      standardFontDataUrl: folder('standard_fonts'),
      wasmUrl: folder('wasm'),
      iccUrl: folder('iccs'),
      enableXfa: false,
    });
    try {
      const view = new PdfView(await task.promise, highlight, onFollow);
      await view.addSheets();
      return view;
    } catch (error) {
      void task.destroy();
      worker.destroy();
      throw error;
    }
  }

  private async addSheets(): Promise<void> {
    const numbers = Array.from({ length: this.pdf.numPages }, (_, i) => i + 1);
    const proxies = await Promise.all(numbers.map((n) => this.pdf.getPage(n)));
    this.sheets = proxies.map((proxy, i) => {
      const { width, height } = proxy.getViewport({ scale: 1 });
      const element = document.createElement('section');
      element.setAttribute('aria-label', `Page ${i + 1}`);
      element.style.aspectRatio = `${width} / ${height}`;
      const marks = document.createElement('div');
      marks.className = 'marks';
      element.append(marks);
      return { proxy, width, height, element, marks, canvas: null, sharpness: 0, drawing: null };
    });
    this.root.append(...this.sheets.map((s) => s.element));
    document.body.replaceChildren(this.root);
    for (const { element } of this.sheets) this.nearby.observe(element);
  }

  /** Reads the text of every page, which takes a few seconds in a long book. */
  async read(skipRules: SkipRules): Promise<PdfText> {
    const pages: PdfPage[] = [];
    for (const { proxy, width, height } of this.sheets) {
      const { items, styles } = await proxy.getTextContent();
      pages.push({ width, height, items: readItems(items, styles, proxy.getViewport({ scale: 1 }).transform) });
    }
    const info = await this.pdf.getMetadata().then((m) => m.info as { Title?: unknown; Language?: unknown }, () => null);
    let locale: string | undefined;
    try {
      locale = typeof info?.Language === 'string' ? Intl.getCanonicalLocales(info.Language)[0] : undefined;
    } catch {
      // Not a language code.
    }
    const text = extractPdfText(pages, skipRules, locale);
    const named = typeof info?.Title === 'string' ? info.Title.replace(/\s+/g, ' ').trim() : '';
    this.title = named.length >= 4 && !NO_TITLE.test(named) ? named.slice(0, 200) : text.heading;
    this.text = text;
    if (this.last) this.sync(this.last);
    return text;
  }

  private onNearby(entries: IntersectionObserverEntry[]): void {
    for (const entry of entries) {
      const sheet = this.sheets.find((s) => s.element === entry.target);
      if (!sheet) continue;
      if (entry.isIntersecting) {
        this.visible.add(sheet);
        void this.draw(sheet);
      } else {
        this.visible.delete(sheet);
        this.erase(sheet);
      }
    }
  }

  private async draw(sheet: Sheet): Promise<void> {
    const zoom = Math.min(visualViewport?.scale ?? 1, MAX_ZOOM);
    const wanted = (sheet.element.clientWidth / sheet.width) * devicePixelRatio * zoom;
    const sharpness = Math.min(wanted, Math.sqrt(MAX_PIXELS / (sheet.width * sheet.height)));
    if (sharpness <= sheet.sharpness * 1.1) return;
    sheet.drawing?.cancel();
    sheet.sharpness = sharpness;

    const viewport = sheet.proxy.getViewport({ scale: sharpness });
    const canvas = document.createElement('canvas');
    canvas.width = Math.ceil(viewport.width);
    canvas.height = Math.ceil(viewport.height);
    const drawing = sheet.proxy.render({ canvas, viewport });
    sheet.drawing = drawing;
    try {
      await drawing.promise;
      if (sheet.drawing !== drawing) return;
      // The old picture stays until the new one is done, so zooming does not flash.
      sheet.canvas?.replaceWith(canvas);
      if (!canvas.isConnected) sheet.element.prepend(canvas);
      if (sheet.canvas) sheet.canvas.width = 0;
      sheet.canvas = canvas;
    } catch {
      // Cancelled, or a broken page, which stays blank.
      if (sheet.drawing === drawing) sheet.sharpness = 0;
    } finally {
      if (sheet.drawing === drawing) sheet.drawing = null;
    }
  }

  private erase(sheet: Sheet): void {
    sheet.drawing?.cancel();
    sheet.drawing = null;
    sheet.sharpness = 0;
    if (!sheet.canvas) return;
    // Frees its memory now rather than some time later.
    sheet.canvas.width = 0;
    sheet.canvas.remove();
    sheet.canvas = null;
    sheet.proxy.cleanup();
  }

  private readonly onZoom = () => {
    clearTimeout(this.resharpen);
    this.resharpen = window.setTimeout(() => this.visible.forEach((sheet) => void this.draw(sheet)), 200);
  };

  private readonly pauseFollowing = () => {
    if (!this.isFollowing) return;
    this.isFollowing = false;
    this.onFollow(false);
  };

  resumeFollow(): void {
    this.isFollowing = true;
    this.onFollow(true);
    if (this.last) this.sync(this.last, true);
  }

  /** How far into an item a character starts, from 0 to 1. */
  private share(item: PdfItem, offset: number): number {
    // The generic font has nearly the same proportions as the real one.
    this.measure.font = `20px ${item.family ?? 'sans-serif'}`;
    const all = this.measure.measureText(item.text).width;
    const part = all > 0 ? this.measure.measureText(item.text.slice(0, offset)).width / all : 0;
    return item.isRtl ? 1 - part : part;
  }

  private mark(block: PdfBlock, start: number, end: number, className: string): HTMLElement[] {
    const { anchors } = block.textMap;
    const made: HTMLElement[] = [];
    let from = Math.max(0, start);
    const stop = Math.min(end, anchors.length);
    while (from < stop) {
      const { node } = anchors[from];
      let to = from + 1;
      while (to < stop && anchors[to].node.item === node.item && anchors[to].node.page === node.page) to++;
      // A space that was put in has no place of its own.
      if (node.nodeValue !== ' ') {
        const { item } = node;
        const last = [...anchors.slice(from, to)].reverse().find((a) => a.node.nodeValue !== ' ')!;
        const [a, b] = [this.share(item, anchors[from].offset), this.share(item, last.offset + 1)].sort((x, y) => x - y);
        const sheet = this.sheets[node.page - 1];
        const box = document.createElement('div');
        box.className = className;
        const percent = (value: number, whole: number) => `${(value / whole) * 100}%`;
        box.style.left = percent(item.x + item.width * a, sheet.width);
        box.style.width = percent(item.width * (b - a), sheet.width);
        box.style.top = percent(item.baseline - item.size * 0.85, sheet.height);
        box.style.height = percent(item.size * 1.15, sheet.height);
        sheet.marks.append(box);
        made.push(box);
      }
      from = to;
    }
    return made;
  }

  sync(position: ActiveSyncPosition, mustScroll = false): void {
    this.last = position;
    const block = this.text?.blocksById.get(position.blockId);
    if (!block || !this.highlight.enabled) return;
    this.clear();
    const { wordStartInBlock: start, wordEndInBlock: end, chunkEndInBlock } = position;
    const hasWord = end > start;
    const sentence = block.sentences.find((s) => start >= s.start && start < s.end) ?? block.sentences[0];
    // Without word timings, all of the passage is marked.
    const isPassage = !hasWord && chunkEndInBlock !== undefined && chunkEndInBlock > start;
    const lines = this.mark(block, isPassage ? start : sentence.start, isPassage ? chunkEndInBlock : sentence.end, 'sentence');
    const word = hasWord ? this.mark(block, start, end, 'word') : [];
    const target = word[0] ?? lines[0];
    if (target && this.isFollowing && this.highlight.autoScroll) this.scrollTo(target, mustScroll);
  }

  private scrollTo(target: HTMLElement, isForced: boolean): void {
    const now = Date.now();
    if (!isForced && now - this.lastScroll < 350) return;
    const box = target.getBoundingClientRect();
    const top = visualViewport?.offsetTop ?? 0;
    const height = visualViewport?.height ?? innerHeight;
    const left = visualViewport?.offsetLeft ?? 0;
    const width = visualViewport?.width ?? innerWidth;
    const isInView =
      box.top > top + height * 0.12 && box.bottom < top + height * 0.72 && box.left >= left && box.right <= left + width;
    if (isInView && !isForced) return;
    this.lastScroll = now;
    const isFar = Math.abs(box.top - top) > 3 * height;
    target.scrollIntoView({ block: 'center', inline: 'center', behavior: isFar ? 'instant' : 'smooth' });
  }

  clear(): void {
    this.root.querySelectorAll('.marks > *').forEach((box) => box.remove());
  }

  /** The word at a point on the screen, or the nearest within a finger's width. */
  placeAt(clientX: number, clientY: number): { blockId: string; charInBlock: number } | null {
    const index = this.sheets.findIndex(({ element }) => {
      const box = element.getBoundingClientRect();
      return clientY >= box.top && clientY <= box.bottom && clientX >= box.left && clientX <= box.right;
    });
    if (index < 0 || !this.text) return null;
    const sheet = this.sheets[index];
    const box = sheet.element.getBoundingClientRect();
    const points = sheet.width / box.width;
    const x = (clientX - box.left) * points;
    const y = (clientY - box.top) * points;

    let nearest: { block: PdfBlock; item: PdfItem; distance: number } | null = null;
    for (const block of this.text.blocks) {
      let before: PdfItem | null = null;
      for (const { node } of block.textMap.anchors) {
        const { item } = node;
        if (item === before || node.page !== index + 1) continue;
        before = item;
        const aside = Math.max(item.x - x, 0, x - (item.x + item.width));
        const above = Math.max(item.baseline - item.size - y, 0, y - (item.baseline + item.size * 0.3));
        const distance = Math.hypot(aside, above);
        if (!nearest || distance < nearest.distance) nearest = { block, item, distance };
      }
    }
    const slack = (TOUCH_SLACK * points) / (visualViewport?.scale ?? 1);
    if (!nearest || nearest.distance > slack) return null;

    const { block, item } = nearest;
    const share = Math.min(Math.max((x - item.x) / item.width, 0), 1);
    const { anchors, spokenText } = block.textMap;
    let char = -1;
    for (let i = 0; i < anchors.length; i++) {
      if (anchors[i].node.item !== item || anchors[i].node.nodeValue === ' ') continue;
      const at = this.share(item, anchors[i].offset);
      if (char >= 0 && (item.isRtl ? at < share : at > share)) break;
      char = i;
    }
    while (char > 0 && spokenText[char - 1] !== ' ') char--;
    return { blockId: block.id, charInBlock: char };
  }

  destroy(): void {
    this.nearby.disconnect();
    removeEventListener('touchmove', this.pauseFollowing);
    removeEventListener('wheel', this.pauseFollowing);
    visualViewport?.removeEventListener('resize', this.onZoom);
    clearTimeout(this.resharpen);
    this.sheets.forEach((sheet) => this.erase(sheet));
    void this.pdf.loadingTask.destroy();
  }
}
