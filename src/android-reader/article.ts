/** An article taken from a web page: only text and its role, so no markup or script can come with it. */
export interface Article {
  title: string;
  site: string;
  byline: string;
  lang: string;
  blocks: ArticleBlock[];
}

export type BlockKind = 'p' | 'h2' | 'h3' | 'ul' | 'ol' | 'quote' | 'pre';

export interface ArticleBlock {
  kind: BlockKind;
  runs: TextRun[];
}

export interface TextRun {
  text: string;
  strong?: boolean;
  em?: boolean;
}

const TAGS: Record<BlockKind, string> = {
  p: 'p',
  h2: 'h2',
  h3: 'h3',
  ul: 'li',
  ol: 'li',
  quote: 'blockquote',
  pre: 'pre',
};

export function isBlockKind(value: unknown): value is BlockKind {
  return typeof value === 'string' && Object.hasOwn(TAGS, value);
}

/** A malformed code would stop the text being cut into sentences. */
function validLanguage(lang: string): string {
  try {
    return Intl.getCanonicalLocales(lang.replace('_', '-'))[0] ?? '';
  } catch {
    return '';
  }
}

/** Replaces the page with the article. Returns the part that is read aloud: the title and the text. */
export function renderArticle(doc: Document, article: Article): Element {
  doc.documentElement.lang = validLanguage(article.lang);
  const source = doc.createElement('div');
  source.className = 'source';
  source.textContent = [article.site, article.byline].filter(Boolean).join(', ');

  const root = doc.createElement('article');
  if (article.title) {
    const title = doc.createElement('h1');
    title.textContent = article.title;
    root.append(title);
  }
  for (const { kind, runs } of article.blocks) {
    const block = doc.createElement(TAGS[kind]);
    for (const run of runs) {
      let node: Node = doc.createTextNode(run.text);
      for (const tag of [run.em && 'em', run.strong && 'strong']) {
        if (!tag) continue;
        const wrapper = doc.createElement(tag);
        wrapper.append(node);
        node = wrapper;
      }
      block.append(node);
    }
    if (kind === 'ul' || kind === 'ol') {
      const list = root.lastElementChild?.localName === kind ? root.lastElementChild : doc.createElement(kind);
      list.append(block);
      root.append(list);
    } else {
      root.append(block);
    }
  }

  doc.body.replaceChildren(source, root);
  return root;
}
