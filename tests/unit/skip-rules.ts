import type { SkipRules } from '../../src/shared/types';

/** What the app sends unless a setting changes it. */
export const SKIP_RULES: SkipRules = {
  skipHeadersFooters: true,
  skipUrls: true,
  skipCitations: true,
  skipParentheses: false,
  skipCodeBlocks: true,
  skipTables: false,
};
