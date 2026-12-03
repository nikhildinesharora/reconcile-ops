export type Status = 'MATCHED' | 'PARTIAL' | 'OVERPAID' | 'AMBIGUOUS' | 'CURRENCY_MISMATCH' | 'CUSTOMER_MISMATCH' | 'UNMATCHED' | 'RESOLVED';
export interface Payment {
  id: string; paymentNumber: string; customerId: string; invoiceNumber: string; amount: string; currency: string;
  paidDate: string; assignedInvoiceId: string | null; manual: boolean; importId: string; sourceRow: number;
}
export interface InvoiceCase {
  id: string; invoiceNumber: string; customerId: string; customerName: string; amount: string; currency: string;
  dueDate: string; paidAmount: string; difference: string; status: Status; reason: string; revision: string;
  payments: Payment[]; candidates: Payment[]; note: string; importId: string; sourceRow: number;
}
export interface Summary {
  invoiceCount: number; paymentCount: number; matchedCount: number; exceptionCount: number; resolvedCount: number;
  unlinkedPaymentCount: number; dataMode: string;
  totals: { currency: string; invoiced: string; received: string; outstanding: string }[];
}
export interface Batch { id: string; kind: string; filename: string; insertedCount: number; skippedCount: number; replayed: boolean; createdAt: string }
export interface AuditEvent { id: string; eventType: string; entityId: string; summary: string; details: string; createdAt: string; actor: string }
export interface ImportIssue { row: number; field: string; message: string }
export type ReviewAction = 'LINK_PAYMENTS' | 'UNLINK_PAYMENTS' | 'ACCEPT_VARIANCE' | 'REOPEN';
