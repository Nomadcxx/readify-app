/** Tells what a site puts around or inside its articles from the articles themselves. */

export interface FoundBlock {
  /** The closest element around all of the text. */
  element: Element;
  text: string;
  isHeading: boolean;
}

/** Words that sites use in the names of these parts. Compared with whole words of a name. */
const PART_NAMES = new RegExp(
  `(^| )(${[
    'news ?letters?',
    'promo(s|ted|tion|tions)?',
    'sponsored',
    'recommend(ed|ations?|er)?',
    'related',
    'relevant terms',
    'most (read|popular|viewed)',
    'popular (box|stories|posts|articles)',
    'trending',
    'taboola',
    'outbrain',
    'author (bio|card|box|info|profile|mini)',
    '(contributors?|authors?) bio',
    'mini bio',
    'about (the )?author',
    'follow author',
    'tag ?(cloud|list)',
    'interlude',
    'quiz',
    'kwizly',
    'share (bar|buttons?|links?|tools?)',
    'social (share|links?|buttons?)',
    'sign ?up',
    'subscribe',
    'paywall',
    'link ?stack',
    'summary collection',
    'content cards?',
    'card headline',
    'captions?',
  ].join('|')})( |$)`
);

const COMMENT_NAMES = /(^| )(comments?|commenting|coral|disqus)( |$)/;

/** Headings over a part that is not the article. The whole heading must match: "Related work" may be a real one. */
const PART_HEADING =
  /^(recommended( for you| stories| reading)?|related( stories| articles| content| topics| posts)?|read (more|next)|more (from|like|stories) .{0,40}|more stories|most (read|popular|viewed)|comments?( ?\(\d+\))?|join (our|the) (commenting forum|conversation|discussion)|next article|previous article|also in .{0,30}|trending( now)?|you (may|might) also like|topics|share this( \w+)?|promoted stories|sponsored( content)?)[:.]?$/i;

/** Single lines between paragraphs. */
const LINE = [
  /^(advertisement|advert|story continues below|article continues (below|after)|skip (past|to) .{0,60}|loading\W*)[.:]?$/i,
  /^(Promoted stories|Sponsored content)/,
  /^(read more|read next|see also|related|recommended|more on this( story)?):/i,
  /^(when you (purchase|buy) through (our )?links|we may earn (a|an) .{0,20}commission)/i,
  /^follow (topics|us|\w+) (and|on) .{0,120}/i,
];
/** An invitation to subscribe, which needs a second sign because people also write about signing up. */
const INVITATION = /\b(sign up|subscribe|get|join|receive|delivered)\b/i;
const TO_WHAT = /\b(newsletters?|(your|straight to your) inbox)\b/i;
const ASKS_READER = /^(sign up|subscribe|get|join|receive|want)\b|\byour (e-?mail )?inbox\b/i;

const PAYWALL_TEXT =
  /\b(read your last free article|subscribe (now )?to (continue|keep) reading|to (continue|keep) reading,? (please )?(subscribe|sign in|log in|create)|this (article|story|post) is for (paid )?(subscribers|members)( only)?|already a subscriber\?)/i;

/** A line with only who wrote it and when. */
const DATE =
  /\b\d+ (seconds?|minutes?|mins?|hours?|days?|weeks?) ago|\b(jan|feb|mar|apr|may|jun|jul|aug|sept?|oct|nov|dec)[a-z]*\.? \d{1,2}\b|\b\d{1,2} (jan|feb|mar|apr|may|jun|jul|aug|sept?|oct|nov|dec)|\b\d{4}-\d\d-\d\d\b/i;

/** A part this large is the article, whatever its name says. */
const MOST = 0.4;

export function saysPaywall(text: string): boolean {
  return text.length < 400 && PAYWALL_TEXT.test(text);
}

/** Leaves out what is not the article. Gives everything back if that would leave too little. */
export function withoutClutter<T extends FoundBlock>(found: T[], root: Element): T[] {
  // Comments can be longer than a short article, but they never hold its beginning.
  const start = found.find(({ text }) => text.length > 100)?.element;
  const isComments = remembered((part: Element) => COMMENT_NAMES.test(namesOf(part)) && !(start && holds(part, start)));
  const blocks = found.filter(({ element }) => !ancestors(element, root).some(isComments));

  const length = (some: T[]) => some.reduce((sum, { text }) => sum + text.length, 0);
  const total = length(blocks);
  const isSmall = remembered((part: Element) => length(blocks.filter(({ element }) => holds(part, element))) < total * MOST);
  const isPart = remembered((element: Element) => PART_NAMES.test(namesOf(element)) && isSmall(element));

  const named = blocks.filter(({ element }) => !ancestors(element, root).some(isPart));
  const kept: T[] = [];
  let read = 0;
  let isInPart = false;
  for (const [index, block] of named.entries()) {
    const { text, isHeading } = block;
    // Such parts come after the article, and anything before the middle is more likely to be in it.
    if (isHeading) isInPart = read > total * 0.5 && PART_HEADING.test(text);
    const isDateLine = index < 4 && text.length < 130 && DATE.test(text) && !/[.!?]["'”’]?$/.test(text);
    read += text.length;
    if (!isInPart && !isDateLine && !isLine(text)) kept.push(block);
  }
  return length(kept) < total * 0.5 ? blocks : kept;
}

function isLine(text: string): boolean {
  // Lists of other stories, run together. No sentence starts this way.
  if (/^RECOMMENDED[A-Z‘“]/.test(text)) return true;
  if (text.length > 300) return false;
  return LINE.some((line) => line.test(text)) || (INVITATION.test(text) && TO_WHAT.test(text) && ASKS_READER.test(text));
}

/** The element and those around it inside the root, also through the edges of embedded components. */
function ancestors(element: Element, root: Element): Element[] {
  const found: Element[] = [];
  for (let at: Element | null = element; at && at !== root; at = parentOf(at)) found.push(at);
  return found;
}

function parentOf(element: Element): Element | null {
  if (element.parentElement) return element.parentElement;
  const top = element.getRootNode();
  return top instanceof ShadowRoot ? top.host : null;
}

function holds(part: Element, element: Element): boolean {
  for (let at: Element | null = element; at; at = parentOf(at)) if (at === part) return true;
  return false;
}

/** "NewsletterSignUp_box" becomes "newsletter sign up box". */
function namesOf(element: Element): string {
  return ['id', 'class', 'data-testid', 'data-component', 'data-component-name']
    .map((name) => element.getAttribute(name) ?? '')
    .join(' ')
    .replace(/([a-z\d])([A-Z])/g, '$1 $2')
    .replace(/[^A-Za-z\d]+/g, ' ')
    .toLowerCase();
}

function remembered(ask: (element: Element) => boolean): (element: Element) => boolean {
  const answers = new Map<Element, boolean>();
  return (element) => {
    const known = answers.get(element) ?? ask(element);
    answers.set(element, known);
    return known;
  };
}
