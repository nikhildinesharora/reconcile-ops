import { describe, expect, it } from 'vitest';
import { csvCell, minorUnits, money } from './format';

describe('exact decimal display', () => {
  it('uses integers rather than floating point for minor units', () => {
    expect(minorUnits('0.10') + minorUnits('0.20')).toBe(30n);
    expect(minorUnits('-50.01')).toBe(-5001n);
  });
  it('formats totals beyond safe floating point precision without rounding cents', () => {
    expect(money('5000000000000000.01', 'USD')).toBe('$5,000,000,000,000,000.01');
    expect(money('-50.01')).toBe('-$50.01');
    expect(money('1400', 'EUR')).toBe('\u20ac1,400.00');
  });
  it('rejects invalid precision and exponent notation', () => {
    for (const value of ['1.001', '1e2', 'NaN', '$1.00', '']) expect(() => minorUnits(value)).toThrow();
  });
});
describe('CSV export safety', () => {
  it('quotes commas, quotes, and newlines', () => { expect(csvCell('A, "B"\nC')).toBe('"A, ""B""\nC"'); });
  it('neutralizes spreadsheet formulas', () => {
    for (const value of ['=1+1', '+SUM(A1)', '@command', '-50', '\t=1']) expect(csvCell(value).startsWith('"\'')).toBe(true);
  });
});
