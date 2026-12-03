import type { InvoiceCase, Status } from './types';

export const labels: Record<Status, string> = {
  MATCHED: 'Matched', PARTIAL: 'Partial payment', OVERPAID: 'Overpayment', AMBIGUOUS: 'Missing reference',
  CURRENCY_MISMATCH: 'Currency mismatch', CUSTOMER_MISMATCH: 'Customer mismatch', UNMATCHED: 'No payment', RESOLVED: 'Variance accepted',
};
export function minorUnits(value: string): bigint {
  if (!/^-?\d+(\.\d{1,2})?$/.test(value)) throw new Error('Invalid decimal amount');
  const negative = value.startsWith('-');
  const [whole, fraction = ''] = value.replace('-', '').split('.');
  return (BigInt(whole) * 100n + BigInt(fraction.padEnd(2, '0'))) * (negative ? -1n : 1n);
}
export function money(value: string, currency = 'USD'): string {
  const minor = minorUnits(value);
  const absolute = minor < 0 ? -minor : minor;
  const sign = minor < 0 ? '-' : '';
  const symbol = ({ USD: '$', EUR: '\u20ac', GBP: '\u00a3' } as Record<string, string>)[currency] ?? currency + ' ';
  return `${sign}${symbol}${new Intl.NumberFormat('en-US').format(absolute / 100n)}.${String(absolute % 100n).padStart(2, '0')}`;
}
export const shortDate = (value: string) => new Intl.DateTimeFormat('en-US', { month: 'short', day: 'numeric', timeZone: 'UTC' }).format(new Date(value + 'T12:00:00Z'));
export const timestamp = (value: string) => new Intl.DateTimeFormat('en-US', { month: 'short', day: 'numeric', hour: 'numeric', minute: '2-digit' }).format(new Date(value));
export const isOpen = (row: InvoiceCase) => !['MATCHED', 'RESOLVED'].includes(row.status);
export function csvCell(value: string): string {
  const safe = /^[=+@\-\t\r]/.test(value) ? "'" + value : value;
  return '"' + safe.replaceAll('"', '""') + '"';
}
export function casesCsv(rows: InvoiceCase[]): string {
  return '\uFEFF' + [
    ['Invoice', 'Customer', 'Currency', 'Due date', 'Invoiced', 'Received', 'Difference', 'Status'],
    ...rows.map(r => [r.invoiceNumber, r.customerName, r.currency, r.dueDate, r.amount, r.paidAmount, r.difference, labels[r.status]]),
  ].map(row => row.map(csvCell).join(',')).join('\r\n');
}
