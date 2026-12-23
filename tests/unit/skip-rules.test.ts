import { describe, expect, it } from 'vitest';
import {
  buildSpokenTextMap,
  createRangeFromSpokenOffsets,
} from '../../src/content/extractor/skip-rules';
import { SKIP_RULES } from './skip-rules';

describe('buildSpokenTextMap & createRangeFromSpokenOffsets', () => {
  it('preserves exact DOM offsets across nested inline elements', () => {
    document.body.innerHTML =
      '<p id="p1">Hello <strong>wonderful</strong> <em>world</em> today.</p>';
    const p = document.getElementById('p1')!;
    const walker = document.createTreeWalker(p, NodeFilter.SHOW_TEXT);
    const nodes: Text[] = [];
    let n = walker.nextNode();
    while (n) {
      nodes.push(n as Text);
      n = walker.nextNode();
    }

    const map = buildSpokenTextMap(nodes, SKIP_RULES);
    expect(map.spokenText).toBe('Hello wonderful world today.');

    const idx = map.spokenText.indexOf('wonderful');
    const range = createRangeFromSpokenOffsets(map, idx, idx + 'wonderful'.length);
    expect(range).not.toBeNull();
    expect(range!.toString()).toBe('wonderful');

    const worldIdx = map.spokenText.indexOf('world');
    const worldRange = createRangeFromSpokenOffsets(map, worldIdx, worldIdx + 5);
    expect(worldRange!.toString()).toBe('world');
  });

  it('strips bracketed citations and URLs while keeping surrounding word anchors aligned', () => {
    document.body.innerHTML =
      '<p id="p2">Rome fell [1, 2] according to https://example.com/rome historians [3].</p>';
    const p = document.getElementById('p2')!;
    const nodes = [p.firstChild as Text];

    const map = buildSpokenTextMap(nodes, {
      ...SKIP_RULES,
      skipCitations: true,
      skipUrls: true,
    });

    expect(map.spokenText).toBe('Rome fell according to historians.');

    const histStart = map.spokenText.indexOf('historians');
    const range = createRangeFromSpokenOffsets(map, histStart, histStart + 'historians'.length);
    expect(range).not.toBeNull();
    expect(range!.toString()).toBe('historians');
  });

  it('strips parenthetical remarks when skipParentheses is enabled', () => {
    document.body.innerHTML =
      '<p id="p3">The model (released in 2026) supports many languages.</p>';
    const p = document.getElementById('p3')!;
    const map = buildSpokenTextMap([p.firstChild as Text], {
      ...SKIP_RULES,
      skipParentheses: true,
    });

    expect(map.spokenText).toBe('The model supports many languages.');
    const supStart = map.spokenText.indexOf('supports');
    const range = createRangeFromSpokenOffsets(map, supStart, supStart + 'supports'.length);
    expect(range!.toString()).toBe('supports');
  });
});
