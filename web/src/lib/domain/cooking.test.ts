import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import {
  cookSteps,
  detectDurations,
  matchStepIngredients,
  sentences,
  splitStep,
  textRuns,
  type StepIngredientCandidate,
} from './cooking';

function fixture<T>(name: string): { cases: T[] } {
  return JSON.parse(readFileSync(fileURLToPath(new URL(`../../../../docs/fixtures/${name}`, import.meta.url)), 'utf8'));
}

describe('timers (docs/fixtures/cooking-timers.json)', () => {
  const { cases } = fixture<{ text: string; expected: Array<{ match: string; seconds: number; name: string }> }>(
    'cooking-timers.json',
  );
  it.each(cases.map((c) => [c.text, c] as const))('%s', (_, c) => {
    const got = detectDurations(c.text).map((d) => ({ match: c.text.slice(d.start, d.end), seconds: d.seconds, name: d.name }));
    expect(got).toEqual(c.expected);
  });
});

describe('step ingredients (docs/fixtures/cooking-step-ingredients.json)', () => {
  const { cases } = fixture<{
    name: string;
    text: string;
    section: string | null;
    ingredients: StepIngredientCandidate[];
    expected: string[];
  }>('cooking-step-ingredients.json');
  it.each(cases.map((c) => [c.name, c] as const))('%s', (_, c) => {
    expect(matchStepIngredients(c.text, c.ingredients, c.section)).toEqual(c.expected);
  });
});

describe('step split (docs/fixtures/cooking-step-split.json)', () => {
  const { cases } = fixture<{ name: string; text: string; expected: string[] }>('cooking-step-split.json');
  it.each(cases.map((c) => [c.name, c] as const))('%s', (_, c) => {
    expect(splitStep(c.text)).toEqual(c.expected);
  });
});

describe('cooking', () => {
  it('keeps abbreviations inside a sentence', () => {
    expect(sentences('Bake ca. 20 Min. until golden. Then rest.')).toEqual(['Bake ca. 20 Min. until golden.', 'Then rest.']);
  });
  it('finds no durations in plain text', () => {
    expect(detectDurations('Salt to taste.')).toEqual([]);
  });
});

describe('cooking mode screens', () => {
  it('splits long steps into parts and skips empty ones', () => {
    const long = 'Sentence one is here. '.repeat(16).trim();
    const got = cookSteps([{ text: 'Chop.', section: ' Sauce ' }, { text: '  ' }, { text: long }]);
    expect(got[0]).toEqual({ text: 'Chop.', section: 'Sauce', step: 0, part: 0, parts: 1 });
    expect(got.length).toBe(9);
    expect(got.slice(1).every((s) => s.step === 2 && s.parts === 8)).toBe(true);
  });

  it('cuts text around durations', () => {
    const runs = textRuns('Simmer for 10 minutes, then serve.');
    expect(runs.map((r) => r.text)).toEqual(['Simmer for ', '10 minutes', ', then serve.']);
    expect(runs[1].duration?.seconds).toBe(600);
  });
});
