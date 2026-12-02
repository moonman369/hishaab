import { describe, expect, it } from '@jest/globals';
import { batteryGuide } from '../../src/features/setup/battery';

describe('maker-specific battery guidance (SPEC-M030 step 5)', () => {
  it("Q-M1: OnePlus (Ayan's Nord CE 4, Android 16) gets its own steps", () => {
    const g = batteryGuide('OnePlus');
    expect(g?.maker).toBe('OnePlus');
    expect(g?.steps.join(' ')).toMatch(/background activity/i);
    expect(g?.steps.join(' ')).toMatch(/auto.?launch/i);
  });

  it('matches the maker name in any case, including the ColorOS family', () => {
    expect(batteryGuide('oneplus')?.maker).toBe('OnePlus');
    expect(batteryGuide('OPPO')?.maker).toBe('OPPO / realme');
    expect(batteryGuide('realme')?.maker).toBe('OPPO / realme');
    expect(batteryGuide('Xiaomi')?.maker).toBe('Xiaomi');
    expect(batteryGuide('samsung')?.maker).toBe('Samsung');
  });

  it('makers without known extra steps get none', () => {
    expect(batteryGuide('Google')).toBeNull();
    expect(batteryGuide('')).toBeNull();
  });
});
