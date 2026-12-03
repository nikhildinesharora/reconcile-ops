import type { ImportIssue } from './types';

export class ApiError extends Error {
  constructor(message: string, public issues: ImportIssue[] = []) { super(message); }
}
export async function api<T>(url: string, options?: RequestInit): Promise<T> {
  const response = await fetch('/api' + url, options);
  const payload = await response.json().catch(() => null);
  if (!response.ok) throw new ApiError(payload?.message ?? 'The request failed. No success was confirmed.', payload?.issues ?? []);
  return payload as T;
}
export const post = <T,>(url: string, data?: unknown) => api<T>(url, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: data === undefined ? undefined : JSON.stringify(data) });
