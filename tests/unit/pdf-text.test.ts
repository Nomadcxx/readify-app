import { describe, expect, it } from 'vitest';
import { extractPdfText, type PdfItem, type PdfPage } from '../../src/android-reader/pdf-text';
import type { SkipRules } from '../../src/shared/types';

const RULES: SkipRules = {
  skipHeadersFooters: true,
  skipUrls: true,
  skipCitations: true,
  skipParentheses: false,
  skipCodeBlocks: true,
  skipTables: false,
};

/** Letters are half as wide as they are high. */
const at = (text: string, x: number, baseline: number, size = 10): PdfItem => ({
  text,
  x,
  baseline,
  size,
  width: (text.length * size) / 2,
});
const column = (lines: string[], x: number, top: number, size = 10) =>
  lines.map((text, i) => at(text, x, top + i * size * 1.2, size));
const page = (...items: PdfItem[]): PdfPage => ({ width: 600, height: 800, items });
const read = (...pages: PdfPage[]) => extractPdfText(pages, RULES).blocks.map((b) => b.spokenText);

/** Lines of one length, as in justified text. */
const fill = (word: string, count: number, width = 40) =>
  Array.from({ length: count }, (_, i) => `${word}${i} `.repeat(width).slice(0, width - 1) + 'x');

describe('PDF text', () => {
  it('reads down one column and then the next', () => {
    const left = fill('left', 6);
    const right = fill('right', 6);
    const items = [
      at('A title across the whole of this page here', 60, 100, 18),
      ...column(left, 50, 200),
      ...column(right, 310, 202),
      at('A line under it all that goes from one side to the other and ends here.', 60, 300),
    ];
    const text = read(page(...items.reverse()));
    expect(text[0]).toBe('A title across the whole of this page here');
    expect(text[1]).toBe([...left, ...right].join(' '));
    expect(text[2]).toMatch(/^A line under it all/);
  });

  it('reads a table across', () => {
    const rows = ['Apples', 'Pears', 'Plums', 'Grapes', 'Figs'];
    const items = rows.flatMap((name, i) => [at(name, 50, 100 + i * 12), at(`${i}.5`, 300, 100 + i * 12)]);
    expect(read(page(...items)).join(' ')).toBe('Apples 0.5 Pears 1.5 Plums 2.5 Grapes 3.5 Figs 4.5');
  });

  it('joins a word split at the end of a line, but keeps a real hyphen', () => {
    const lines = ['Owls are a well-known example of an algo-', 'rithm in nature, and this makes them well-', 'known to all of the engineers in the room.'];
    expect(read(page(...column(lines, 50, 100)))).toEqual([
      'Owls are a well-known example of an algorithm in nature, and this makes them well-known to all of the engineers in the room.',
    ]);
  });

  it('leaves out what nearby pages repeat at the edge, and page numbers', () => {
    const make = (n: number) =>
      page(
        at('The Silent Wing', 50, 40),
        at(`${n}`, 500, 40),
        ...column([`Page text number ${'abc'[n - 1]} stands here alone.`], 50, 200),
        at(`Chapter ${n} of this book`, 50, 770)
      );
    expect(read(make(1), make(2), make(3))).toEqual([
      'Page text number a stands here alone.',
      'Page text number b stands here alone.',
      'Page text number c stands here alone.',
    ]);
  });

  it('keeps text that starts alike on every page', () => {
    const make = (n: number) => page(at('Reading list', 50, 40), ...column([`Week ${n} starts here.`, `Owls in week ${n}, as told.`], 50, 80));
    expect(read(make(1), make(2)).join(' ')).toBe('Week 1 starts here. Owls in week 1, as told. Week 2 starts here. Owls in week 2, as told.');
  });

  it('keeps a line at the edge that only one page has', () => {
    const pages = ['One thing is said here.', 'Quite another is said here.'].map((text) => page(at(text, 50, 40)));
    expect(read(...pages)).toEqual(['One thing is said here.', 'Quite another is said here.']);
  });

  it('goes on with a sentence on the next page, past a footnote', () => {
    const first = page(
      ...column([...fill('owl', 2), 'The owl flies over the field and then it'.padEnd(40, 'x')], 50, 600),
      at('1 A footnote in smaller letters.', 50, 740, 7)
    );
    const second = page(...column(['Lands on a branch in the dark.'], 50, 100));
    const result = extractPdfText([first, second], RULES);
    expect(result.blocks.map((b) => b.pageNumber)).toEqual([1, 1]);
    expect(result.blocks[0].spokenText).toMatch(/then it\S* Lands on a branch in the dark\.$/);
    expect(result.blocks[1].spokenText).toBe('1 A footnote in smaller letters.');
    const { anchors } = result.blocks[0].textMap;
    expect(anchors[0].node.page).toBe(1);
    expect(anchors.at(-1)!.node.page).toBe(2);
  });

  it('goes on with a sentence after a picture at the top of the next column', () => {
    const left = [...fill('left', 5), 'many other tasks have also'.padEnd(40, 'x')];
    const items = [
      ...column(left, 50, 200),
      at('iter', 330, 160, 6),
      ...column(['Figure 1. How training goes on over time.', 'The deeper one has the higher error rate.'], 310, 180),
      ...column(['greatly benefited from very deep models.', ...fill('right', 4)], 310, 230),
    ];
    const text = read(page(...items));
    expect(text.find((t) => t.startsWith('left0'))).toMatch(/have also\S* greatly benefited from very deep models\./);
    expect(text.some((t) => t.startsWith('greatly'))).toBe(false);
  });

  it('does not take a reference at the start of a line for a list', () => {
    const lines = ['This has been addressed by layers', '[16], which enable networks with many', '12) more layers than before.'];
    expect(read(page(...column(lines, 50, 100)))).toEqual([
      'This has been addressed by layers, which enable networks with many 12) more layers than before.',
    ]);
    expect(read(page(...column(['1. Owls', '2. Bats', '3. Moths'], 50, 100)))).toEqual(['1. Owls', '2. Bats', '3. Moths']);
  });

  it('keeps centred lines together', () => {
    const items = [at('Permission is granted to reproduce the tables or', 50, 100), at('scholarly works.', 130, 112)];
    expect(read(page(...items))).toEqual(['Permission is granted to reproduce the tables or scholarly works.']);
  });

  it('leaves out the numbers of notes, but not powers', () => {
    const items = [at('Our competitions', 50, 100), at('1', 131, 96, 6), at('used 10', 140, 100), at('5', 175, 96, 6), at('owls.', 184, 100)];
    expect(read(page(...items))).toEqual(['Our competitions used 105 owls.']);
  });

  it('starts a paragraph at a space, an indent or a heading', () => {
    const items = [
      at('Flight', 50, 80, 14),
      ...column(['Owls fly at night over the fields and', 'they make no sound at all.'], 50, 110),
      ...column(['Bats fly at night too, but they are', 'loud to those who can hear it, and'], 65, 134).map((item, i) =>
        i === 1 ? { ...item, x: 50 } : item
      ),
      at('Moths listen for them and hide.', 50, 190),
    ];
    expect(read(page(...items))).toEqual([
      'Flight',
      'Owls fly at night over the fields and they make no sound at all.',
      'Bats fly at night too, but they are loud to those who can hear it, and',
      'Moths listen for them and hide.',
    ]);
  });

  it('puts words apart that the file only places apart', () => {
    expect(read(page(at('Owls', 50, 100), at('fly', 75, 100), at('ing', 90, 100), at('.', 105, 100)))).toEqual(['Owls flying.']);
  });

  it('applies the skip rules over the end of a line', () => {
    expect(read(page(...column(['Owls are quiet [1,', '2] and quick.'], 50, 100)))).toEqual(['Owls are quiet and quick.']);
  });

  it('counts pages without text and finds the title', () => {
    const result = extractPdfText(
      [page(at('How Owls Fly', 50, 100, 24), ...column(fill('word', 5), 50, 200)), page()],
      RULES
    );
    expect(result.silentPages).toBe(1);
    expect(result.heading).toBe('How Owls Fly');
    expect(extractPdfText([page()], RULES)).toMatchObject({ chunks: [], silentPages: 1, heading: '' });
  });
});
