import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { contrastRatio, over, themes, type Theme } from '../src/index.ts';

/** SPEC-M050 / HLD §6.2: every colour must pass contrast checks in both themes (WCAG AA, 4.5:1 for text). */
const AA = 4.5;

function backgrounds(t: Theme): Record<string, string> {
  return { page: t.bg.page, panel: over(t.bg.panel, t.bg.page), control: t.bg.control };
}

function foregrounds(t: Theme): Record<string, string> {
  return {
    'text.primary': t.text.primary,
    'text.soft': t.text.soft,
    'text.muted': t.text.muted,
    'accent.gold': t.accent.gold,
    'money.credit': t.money.credit,
    'money.debit': t.money.debit,
    'status.review': t.status.review,
    'status.ok': t.status.ok,
    'status.error': t.status.error,
  };
}

describe('design tokens', () => {
  for (const t of [themes.dark, themes.light]) {
    it(`${t.name}: every text-like colour reaches ${AA}:1 on page, panel and control`, () => {
      const failures: string[] = [];
      for (const [fgName, fg] of Object.entries(foregrounds(t))) {
        for (const [bgName, bg] of Object.entries(backgrounds(t))) {
          const r = contrastRatio(fg, bg);
          if (r < AA) failures.push(`${fgName} on ${bgName}: ${r.toFixed(2)}`);
        }
      }
      assert.deepEqual(failures, []);
    });

    it(`${t.name}: the active pill (inverted text) and text on gold are readable`, () => {
      assert.ok(contrastRatio(t.onInverse, t.inverse) >= AA);
      assert.ok(contrastRatio(t.onAccent, t.accent.gold) >= AA);
    });
  }

  it('both themes define the same token names', () => {
    const keys = (o: object): string[] =>
      Object.entries(o).flatMap(([k, v]) => (typeof v === 'object' && v !== null ? keys(v).map((s) => `${k}.${s}`) : [k]));
    assert.deepEqual(keys(themes.dark).filter((k) => k !== 'name'), keys(themes.light).filter((k) => k !== 'name'));
  });

  it('contrast maths matches known WCAG values', () => {
    assert.equal(contrastRatio('#000000', '#FFFFFF').toFixed(1), '21.0');
    assert.equal(contrastRatio('#777777', '#FFFFFF').toFixed(2), '4.48');
    assert.equal(over('rgba(255,255,255,0.5)', '#000000'), '#808080');
  });
});
