import { findMainContentRoot } from '../content/extractor';
import { collectReadableBlocks } from '../content/extractor/shadow-walker';
import type { SkipRules } from '../shared/types';
import { saysPaywall, withoutClutter } from './clutter';
import type { Article, ArticleBlock, BlockKind, TextRun } from './article';

/** What the app learns from a page. It is the page's own word, so the app must not trust it. */
export interface Capture {
  url: string;
  article: Article;
  /** Only a free preview is on the page. */
  isPreview: boolean;
  /** All of the page has arrived, though scripts may still add to it. */
  isParsed: boolean;
  /** The page is for signing in, not for reading. */
  isSignIn: boolean;
  /** Where the page says to sign in. */
  signInUrl: string;
}

/** Code and web addresses stay in: the reader decides about those, and can change its mind. */
const RULES: SkipRules = {
  skipHeadersFooters: true,
  skipUrls: false,
  skipCitations: true,
  skipParentheses: false,
  skipCodeBlocks: false,
  skipTables: false,
};

/** The article itself on Substack and Wikipedia, without the buttons and banners around it. */
const KNOWN_BODIES = '.available-content .body.markup, #mw-content-text';

/** Things inside an article that are not part of it. Images are not shown, so neither are captions. */
const NOT_ARTICLE = [
  'figcaption',
  'form',
  '#comments',
  '.comments',
  '.subscription-widget-wrap',
  '.subscription-widget-wrap-editor',
  '.button-wrapper',
  '.embedded-post-wrap',
  '.digest-post-embed',
  '.footnote-anchor',
  '.footnote-number',
  '.mw-editsection',
  '.reference',
  '.infobox',
  '.hatnote',
  '.ambox',
  '.navbox',
].join(',');

/** Longer than a menu entry or a button. */
const LONG_TEXT = 150;

const PAYWALL = '[data-testid="paywall"], .paywall';

export function capture(win: Window = window): Capture {
  const doc = win.document;
  const restore = expandSections(doc);
  try {
    const root = doc.querySelector<HTMLElement>(KNOWN_BODIES) ?? findMainContentRoot(doc, RULES);
    const title = titleOf(doc, root);
    const { blocks, isCut } = blocksOf(root as HTMLElement, title);

    const paywall = doc.querySelector(PAYWALL);
    const signIn = paywall?.querySelector<HTMLAnchorElement>('a[href*="sign-in"], a[href*="login"]');
    return {
      url: addressOf(win.location),
      article: {
        title,
        site: meta(doc, 'og:site_name') || win.location.hostname.replace(/^www\./, ''),
        byline: authorOf(doc),
        lang: doc.documentElement.lang,
        blocks,
      },
      isPreview: paywall !== null || isCut,
      isParsed: doc.readyState !== 'loading',
      isSignIn: /\/(sign|log)[-_]?in\b/i.test(win.location.pathname) || isVisible(doc.querySelector('input[type=password]')),
      signInUrl: signIn?.href ?? '',
    };
  } finally {
    restore();
  }
}

/** Shows the article's closed sections, which would otherwise count as hidden. Returns how to close them again. */
function expandSections(doc: Document): () => void {
  const undo: Array<() => void> = [];
  for (const toggle of doc.querySelectorAll('[aria-expanded="false"][aria-controls]')) {
    const section = doc.getElementById(toggle.getAttribute('aria-controls')!);
    // A menu is links, and a section is paragraphs.
    if (!section?.closest('article, main, [role="main"]') || !section.querySelector('p')) continue;
    if (section.closest('nav, [role="menu"]')) continue;
    const before = ['hidden', 'aria-hidden', 'style'].map((name) => [name, section.getAttribute(name)] as const);
    section.removeAttribute('hidden');
    section.removeAttribute('aria-hidden');
    (section as HTMLElement).style.setProperty('display', 'block', 'important');
    undo.push(() => {
      for (const [name, value] of before) {
        if (value === null) section.removeAttribute(name);
        else section.setAttribute(name, value);
      }
    });
  }
  return () => undo.forEach((step) => step());
}

function blocksOf(root: HTMLElement, title: string): { blocks: ArticleBlock[]; isCut: boolean } {
  const all = collectReadableBlocks(root, RULES)
    .map(({ element, textNodes }) => ({
      element: closestAround(textNodes),
      kind: kindOf(element),
      runs: runsOf(element, textNodes),
      isLink: textNodes.every((node) => node.parentElement?.closest('a')),
    }))
    .filter(({ runs }) => runs.length > 0)
    .map((block) => ({ ...block, text: textOf(block), isHeading: block.kind.startsWith('h') }));
  const isCut = all.some(({ text }) => saysPaywall(text));

  // Pages that part their text with line breaks have few or no paragraphs to find.
  const paragraphs = (root.innerText ?? '').split(/\n\s*\n/).map(clean).filter(Boolean);
  const length = (texts: string[]) => texts.reduce((sum, text) => sum + text.length, 0);
  const loose = paragraphs.filter((text) => text.length > LONG_TEXT);
  const kept = all.map(({ text }) => text);
  const missed = loose.filter((text) => !kept.some((block) => text.includes(block) || block.includes(text)));
  if (length(missed) > length(kept)) {
    return { blocks: paragraphs.map((text) => ({ kind: 'p', runs: [{ text }] })), isCut };
  }

  // The title is kept apart, so it is not read twice. What stands above it is not the article.
  const titleAt = all.slice(0, 5).map(({ text }) => letters(text)).lastIndexOf(letters(title));
  // Some pages put the title, author and date in one piece above the article.
  const isTitleBox = ({ element, text }: (typeof all)[number], index: number) =>
    index < 4 && element.localName !== 'p' && text.length < 500 && title.length > 15 && letters(text).includes(letters(title));
  const found = withoutClutter(
    all.slice(titleAt + 1).filter((block, index) => !isTitleBox(block, index) && !saysPaywall(block.text)),
    root
  );
  // Menus before and after the article, and the headings left without anything under them.
  while (found[0]?.isLink) found.shift();
  while (found.at(-1)?.isLink || found.at(-1)?.isHeading) found.pop();
  return { blocks: found.map(({ kind, runs }) => ({ kind, runs })), isCut };
}

function closestAround(nodes: Text[]): Element {
  let around = nodes[0].parentElement!;
  while (around.parentElement && !nodes.every((node) => around.contains(node))) around = around.parentElement;
  return around;
}

function isVisible(element: Element | null): boolean {
  return element !== null && element.getClientRects().length > 0;
}

function kindOf(element: Element): BlockKind {
  const list = element.closest('ul, ol');
  if (element.closest('blockquote')) return 'quote';
  switch (element.localName) {
    case 'h1':
    case 'h2':
      return 'h2';
    case 'h3':
    case 'h4':
    case 'h5':
    case 'h6':
      return 'h3';
    case 'pre':
      return 'pre';
  }
  if (element.closest('li') && list) return list.localName as 'ul' | 'ol';
  return 'p';
}

function runsOf(block: Element, nodes: Text[]): TextRun[] {
  const isCode = block.localName === 'pre';
  const runs: TextRun[] = [];
  for (const node of nodes) {
    const parent = node.parentElement;
    if (!parent || parent.closest(NOT_ARTICLE)) continue;
    const isInside = (tags: string) => {
      const found = parent.closest(tags);
      return found !== null && block.contains(found);
    };
    const run: TextRun = { text: isCode ? node.data : node.data.replace(/\s+/g, ' ') };
    if (isInside('strong, b')) run.strong = true;
    if (isInside('em, i')) run.em = true;
    const last = runs.at(-1);
    // Nodes of only spaces are not collected, so look for one that stood between these two.
    if (last && node.previousSibling?.nodeType !== Node.TEXT_NODE && hasSpaceBefore(node, block)) {
      if (!/\s$/.test(last.text) && !/^\s/.test(run.text)) last.text += ' ';
    }
    if (last && last.strong === run.strong && last.em === run.em) last.text += run.text;
    else runs.push(run);
  }
  return runs.some(({ text }) => text.trim()) ? runs : [];
}

/** True for a line break or a node of only spaces just before this one. */
function hasSpaceBefore(node: Node, block: Element): boolean {
  const walker = node.ownerDocument!.createTreeWalker(block, NodeFilter.SHOW_TEXT | NodeFilter.SHOW_ELEMENT);
  walker.currentNode = node;
  for (let before = walker.previousNode(); before; before = walker.previousNode()) {
    if (before.nodeType === Node.TEXT_NODE) return !(before as Text).data.trim();
    if ((before as Element).localName === 'br') return true;
  }
  return false;
}

function textOf(block: ArticleBlock): string {
  return clean(block.runs.map(({ text }) => text).join(''));
}

/** For comparing titles, whose quotes and spaces differ from place to place. */
function letters(text: string): string {
  return text.toLowerCase().replace(/[^\p{L}\p{N}]/gu, '');
}

function clean(text: string | null | undefined): string {
  return (text ?? '').replace(/\s+/g, ' ').trim();
}

function meta(doc: Document, name: string): string {
  return clean(doc.querySelector(`meta[property="${name}"], meta[name="${name}"]`)?.getAttribute('content'));
}

function titleOf(doc: Document, root: Element): string {
  const shared = meta(doc, 'og:title');
  const article = root.closest('article');
  const [inside, anywhere] = [[root === doc.body ? article : root, article], [doc]].map((parts) =>
    parts.map((part) => clean(part?.querySelector('h1')?.textContent)).find(Boolean)
  );
  // On some sites the only h1 is the site's own name.
  if (inside && letters(inside) !== letters(meta(doc, 'og:site_name'))) return inside;
  if (anywhere && (!shared || shared.includes(anywhere))) return anywhere;
  return shared || anywhere || clean(doc.title);
}

function authorOf(doc: Document): string {
  const author = meta(doc, 'author');
  // Some sites put a profile address there.
  return /^https?:/.test(author) ? '' : author;
}

/** Without what only says how the reader got here, so the same article is recognised next time. */
function addressOf(location: Location): string {
  const url = new URL(location.href);
  url.hash = '';
  for (const name of [...url.searchParams.keys()]) {
    if (/^(utm_|fbclid$|gclid$|r$|triedRedirect$|showWelcome)/.test(name)) url.searchParams.delete(name);
  }
  return url.href;
}
