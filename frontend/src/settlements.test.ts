import { describe, it, expect } from 'vitest';
import { minorMoney } from './SettlementLab';

describe('settlement money evidence', () => {
  it('formats integer minor units without floating point conversion', () => {
    expect(minorMoney('7700','USD')).toBe('$77.00');
    expect(minorMoney('-100','USD')).toBe('-$1.00');
    expect(minorMoney('9007199254740993','USD')).toBe('$90,071,992,547,409.93');
  });
  it('does not combine mixed-currency or absent totals', () => {
    expect(minorMoney(null,'MIXED')).toBe('Not combined');
    expect(minorMoney('100','MIXED')).toBe('Not combined');
  });
});
