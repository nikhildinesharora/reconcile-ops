import { useCallback, useEffect, useRef, useState, type ReactNode } from 'react';
import { ArrowDownToLine, ArrowUpFromLine, Check, CheckCheck, ChevronDown, ChevronRight, CircleAlert, CircleCheck,
  Clock3, Database, FileCheck2, FileSpreadsheet, Files, GitCompareArrows, History, Inbox, Link2, LoaderCircle, Menu,
  RefreshCw, Search, ShieldCheck, SquareStack, Unlink2, X } from 'lucide-react';
import { api, ApiError, post } from './api';
import { casesCsv, isOpen, labels, minorUnits, money, shortDate, timestamp } from './format';
import type { AuditEvent, Batch, ImportIssue, InvoiceCase, Payment, ReviewAction, Status, Summary } from './types';
import SettlementLab from './SettlementLab';

type Page = 'reconciliation' | 'payments' | 'imports' | 'activity' | 'settlements';
type Filter = 'all' | 'review' | 'matched' | 'resolved';
const pages: { id: Page; label: string; icon: typeof Inbox }[] = [
  { id: 'reconciliation', label: 'Reconciliation', icon: GitCompareArrows },
  { id: 'payments', label: 'Payments', icon: ArrowDownToLine },
  { id: 'settlements', label: 'Settlement lab', icon: Database },
  { id: 'imports', label: 'Imports', icon: Files },
  { id: 'activity', label: 'Activity log', icon: History },
];
function StatusBadge({ status }: { status: Status }) {
  return <span className={`status status-${status.toLowerCase()}`}>
    {status === 'MATCHED' ? <Check size={13} /> : status === 'RESOLVED' ? <CheckCheck size={13} /> : <span className="status-mark" />}{labels[status]}</span>;
}
function Empty({ title, children }: { title: string; children?: ReactNode }) {
  return <div className="empty"><FileCheck2 size={30} strokeWidth={1.3} /><h3>{title}</h3>{children}</div>;
}
function useDialog(open: boolean, dismiss: () => void) {
  const ref = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (!open) return;
    const previous = document.activeElement as HTMLElement | null;
    ref.current?.querySelector<HTMLElement>('button, input, textarea, select')?.focus();
    const handler = (event: KeyboardEvent) => {
      if (event.key === 'Escape') dismiss();
      if (event.key !== 'Tab') return;
      const targets = Array.from(ref.current?.querySelectorAll<HTMLElement>('button:not(:disabled), input, textarea, select, a[href]') ?? []).filter(el => el.getClientRects().length > 0);
      const first = targets[0], last = targets[targets.length - 1];
      if (event.shiftKey && document.activeElement === first) { event.preventDefault(); last?.focus(); }
      else if (!event.shiftKey && document.activeElement === last) { event.preventDefault(); first?.focus(); }
    };
    document.addEventListener('keydown', handler);
    return () => { document.removeEventListener('keydown', handler); previous?.focus(); };
  }, [open, dismiss]);
  return ref;
}

export default function App() {
  const [page, setPage] = useState<Page>('reconciliation');
  const [cases, setCases] = useState<InvoiceCase[]>([]);
  const [payments, setPayments] = useState<Payment[]>([]);
  const [batches, setBatches] = useState<Batch[]>([]);
  const [events, setEvents] = useState<AuditEvent[]>([]);
  const [summary, setSummary] = useState<Summary | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [toast, setToast] = useState('');
  const [filter, setFilter] = useState<Filter>('all');
  const [currency, setCurrency] = useState('ALL');
  const [search, setSearch] = useState('');
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [importOpen, setImportOpen] = useState(false);
  const [running, setRunning] = useState(false);
  const [mobileNav, setMobileNav] = useState(false);
  const [unlinkedOnly, setUnlinkedOnly] = useState(false);
  const [refreshed, setRefreshed] = useState('');
  const refresh = useCallback(async () => {
    const [c, p, b, e, s] = await Promise.all([
      api<InvoiceCase[]>('/cases'), api<Payment[]>('/payments'), api<Batch[]>('/imports'), api<AuditEvent[]>('/audit'), api<Summary>('/summary'),
    ]);
    setCases(c); setPayments(p); setBatches(b); setEvents(e); setSummary(s);
    setError(''); setRefreshed(new Date().toISOString());
  }, []);
  useEffect(() => { refresh().catch(e => setError(e.message)).finally(() => setLoading(false)); }, [refresh]);
  useEffect(() => { if (!toast) return; const timer = window.setTimeout(() => setToast(''), 6500); return () => clearTimeout(timer); }, [toast]);
  const navigate = (id: Page) => { setPage(id); setSearch(''); setMobileNav(false); setSelectedId(null); };
  const selected = cases.find(row => row.id === selectedId);
  const term = search.trim().toLowerCase();
  const filtered = cases.filter(row => (currency === 'ALL' || row.currency === currency)
    && `${row.invoiceNumber} ${row.customerName} ${row.customerId}`.toLowerCase().includes(term)
    && (filter === 'all' || (filter === 'review' && isOpen(row)) || (filter === 'matched' && row.status === 'MATCHED') || (filter === 'resolved' && row.status === 'RESOLVED')));
  const shownPayments = payments.filter(row => (!unlinkedOnly || !row.assignedInvoiceId) && `${row.paymentNumber} ${row.customerId} ${row.invoiceNumber}`.toLowerCase().includes(term));
  const selectedCurrency = currency === 'ALL' ? 'USD' : currency;
  const total = summary?.totals.find(t => t.currency === selectedCurrency);
  const run = async () => {
    setRunning(true);
    try { await post('/reconcile'); await refresh(); setToast('Reconciliation refreshed. Latest evidence recorded in the activity log.'); }
    catch (e) { setError((e as Error).message); }
    finally { setRunning(false); }
  };
  const exportRows = () => {
    const url = URL.createObjectURL(new Blob([casesCsv(filtered)], { type: 'text/csv;charset=utf-8;' }));
    const anchor = document.createElement('a'); anchor.href = url; anchor.download = 'reconcileops-invoices.csv'; anchor.click();
    window.setTimeout(() => URL.revokeObjectURL(url), 1000);
  };
  const dismissImport = useCallback(() => setImportOpen(false), []);
  return <div className="app-shell">
    <a className="skip-link" href="#main">Skip to workspace</a>
    {mobileNav && <button className="nav-scrim" aria-label="Close navigation" onClick={() => setMobileNav(false)} />}
    <aside className={`sidebar ${mobileNav ? 'sidebar-open' : ''}`}>
      <a className="brand" href="#" onClick={e => { e.preventDefault(); navigate('reconciliation'); }}><span className="brand-symbol"><SquareStack size={21} /></span>ReconcileOps<span className="brand-period">.</span></a>
      <div className="workspace-switch"><span className="workspace-avatar">N</span><div><strong>Northstar workspace</strong><span>Local prototype</span></div><ChevronDown size={14} /></div>
      <span className="nav-label">WORKSPACE</span>
      <nav aria-label="Workspace">{pages.map(({ id, label, icon: Icon }) => <button key={id} className={`nav-item ${page === id ? 'active' : ''}`} aria-current={page === id ? 'page' : undefined} onClick={() => navigate(id)}>
        <Icon size={18} /><span>{label}</span>{id === 'reconciliation' && !!summary?.exceptionCount && <b>{summary.exceptionCount}</b>}
      </button>)}</nav>
      <div className="sidebar-footer"><ShieldCheck size={18} /><div><strong>Local-only workspace</strong><span>No bank connection</span></div></div>
      <div className="profile"><span className="profile-avatar">LR</span><div><strong>Local reviewer</strong><span>Single-user prototype</span></div></div>
    </aside>
    <div className="workspace">
      <header className="topbar"><div className="breadcrumb"><button className="icon-button mobile-menu" title="Open navigation" aria-label="Open navigation" onClick={() => setMobileNav(true)}><Menu size={20} /></button><span>Workspace</span><ChevronRight size={14} /><strong>{pages.find(p => p.id === page)?.label}</strong></div><span className="environment"><span />Local prototype</span></header>
      <main id="main" className={selected ? 'main has-detail' : 'main'}>
        <div className="page-head"><div><div className="eyebrow">{page === 'settlements' ? 'PAYMENT OPERATIONS' : 'ACCOUNTS RECEIVABLE'}</div><h1>{pages.find(p => p.id === page)?.label}</h1><p>{page === 'reconciliation' ? 'Invoice and payment evidence, in one place.' : page === 'payments' ? 'Imported receipts and their invoice references.' : page === 'imports' ? 'Source files, validation, and import history.' : page === 'settlements' ? 'Internal records, processor events, and bank settlements.' : 'A chronological record of imports and reviewer decisions.'}</p></div>
          {page !== 'settlements' && <div className="head-actions"><button className="button" onClick={() => setImportOpen(true)}><ArrowUpFromLine size={16} />Import CSV</button>{page === 'reconciliation' && <button className="button primary" disabled={running || loading} onClick={run}>{running ? <LoaderCircle className="spin" size={16} /> : <RefreshCw size={16} />}Run reconciliation</button>}</div>}
        </div>
        <div className="demo-banner"><span><span className="demo-tag">SYNTHETIC DEMO</span><span>Fictional records. No real financial activity.</span></span><span className="rules-label"><ShieldCheck size={14} />Rule-based matching</span></div>
        {error && <div className="error-banner" role="alert"><CircleAlert size={18} /><span>{error}</span><button className="text-button" onClick={() => { setLoading(true); refresh().catch(e => setError(e.message)).finally(() => setLoading(false)); }}>Retry</button></div>}
        {loading ? <div className="loading"><LoaderCircle className="spin" size={23} />Loading workspace</div> : <>
          {page === 'reconciliation' && <>
            <section className="metrics" aria-label="Reconciliation summary">
              <div className="metric"><span>Invoices</span><strong>{summary?.invoiceCount ?? 0}</strong><small>Across all currencies</small></div>
              <div className="metric"><span>Matched</span><strong className="positive">{summary?.matchedCount ?? 0}<CircleCheck size={19} /></strong><small>Exact reference and amount</small></div>
              <div className="metric"><span>Needs review</span><strong className="warning">{summary?.exceptionCount ?? 0}<CircleAlert size={19} /></strong><small>Exceptions remain open</small></div>
              <div className="metric"><span>Outstanding <b>{selectedCurrency}</b></span><strong>{money(total?.outstanding ?? '0.00', selectedCurrency)}</strong><small>Invoice balance, before write-offs</small></div>
            </section>
            <div className="workbench">
              <section className="records-pane" aria-label="Invoices">
                <div className="table-top"><div className="tabs" role="tablist" aria-label="Invoice status">{([
                  ['all', 'All invoices', cases.length], ['review', 'Needs review', summary?.exceptionCount ?? 0], ['matched', 'Matched', summary?.matchedCount ?? 0], ['resolved', 'Resolved', summary?.resolvedCount ?? 0],
                ] as [Filter, string, number][]).map(([id, label, count]) => <button key={id} role="tab" aria-selected={filter === id} className={filter === id ? 'selected' : ''} onClick={() => setFilter(id)}>{label}<span>{count}</span></button>)}</div></div>
                <div className="table-tools"><label className="search"><Search size={16} /><input aria-label="Search invoices" placeholder="Search invoice or customer..." value={search} onChange={e => setSearch(e.target.value)} /></label><div className="filter-tools"><label className="select-wrap"><span className="sr-only">Currency</span><select aria-label="Currency" value={currency} onChange={e => setCurrency(e.target.value)}><option value="ALL">All currencies</option>{(summary?.totals ?? []).map(t => <option key={t.currency}>{t.currency}</option>)}</select><ChevronDown size={14} /></label><button className="icon-button" title="Export filtered invoices" aria-label="Export filtered invoices" onClick={exportRows} disabled={!filtered.length}><ArrowDownToLine size={17} /></button></div></div>
                <div className="table-scroll"><table className="invoice-table"><thead><tr><th>Invoice / customer</th><th>Due date</th><th className="numeric">Invoiced</th><th className="numeric">Received</th><th>Status</th><th><span className="sr-only">Details</span></th></tr></thead><tbody>{filtered.map(row => <tr key={row.id} className={selectedId === row.id ? 'selected-row' : ''} onClick={() => setSelectedId(row.id)}>
                  <td><button className="invoice-link" onClick={() => setSelectedId(row.id)}>{row.invoiceNumber}</button><span className="customer-name">{row.customerName}</span></td><td className="date-cell">{shortDate(row.dueDate)}</td><td className="numeric">{money(row.amount, row.currency)}<small>{row.currency}</small></td><td className="numeric">{money(row.paidAmount, row.currency)}{minorUnits(row.difference) !== 0n && <small className={minorUnits(row.difference) > 0n ? 'warning' : ''}>{money(row.difference, row.currency)} difference</small>}</td><td><StatusBadge status={row.status} /></td><td><ChevronRight className="row-chevron" size={15} /></td>
                </tr>)}</tbody></table></div>
                {!filtered.length && <Empty title={cases.length ? 'No invoices match these filters' : 'No invoices imported'} />}
                <div className="table-footer"><span>{filtered.length} of {cases.length} invoices</span><span><Clock3 size={13} />{refreshed ? `Updated ${timestamp(refreshed)}` : 'Not refreshed'}</span></div>
                <div className="evidence-note"><ShieldCheck size={15} /><span>Exact matches require the same customer, currency, invoice reference, and payment total. Unreferenced payments always require review.</span></div>
              </section>
              {selected && <ReviewPanel key={selected.id + selected.revision + selected.status} row={selected} onClose={() => setSelectedId(null)} onSaved={async message => { await refresh(); setToast(message); }} />}
            </div>
          </>}
          {page === 'payments' && <section className="records-pane standalone" aria-label="Payments"><div className="section-heading"><h2>Payment register <span>{payments.length}</span></h2><label className="checkbox-label"><input type="checkbox" checked={unlinkedOnly} onChange={e => setUnlinkedOnly(e.target.checked)} />Unlinked only <b>{summary?.unlinkedPaymentCount ?? 0}</b></label></div><div className="table-tools"><label className="search"><Search size={16} /><input aria-label="Search payments" placeholder="Search payment, customer, or invoice..." value={search} onChange={e => setSearch(e.target.value)} /></label></div><div className="table-scroll"><table><thead><tr><th>Payment</th><th>Customer</th><th>Invoice reference</th><th>Paid date</th><th className="numeric">Amount</th><th>Link status</th></tr></thead><tbody>{shownPayments.map(p => <tr key={p.id}><td><strong>{p.paymentNumber}</strong><small>Source record {p.sourceRow}</small></td><td>{p.customerId}</td><td>{p.invoiceNumber || <span className="muted">No reference</span>}</td><td>{shortDate(p.paidDate)}</td><td className="numeric">{money(p.amount, p.currency)}<small>{p.currency}</small></td><td>{p.assignedInvoiceId ? <span className="inline-status positive"><Link2 size={14} />{p.manual ? 'Reviewer linked' : 'Reference linked'}</span> : <span className="inline-status warning"><CircleAlert size={14} />Unlinked</span>}</td></tr>)}</tbody></table></div>{!shownPayments.length && <Empty title="No payments found" />}<div className="table-footer"><span>{shownPayments.length} payments</span><span>Original amounts preserved</span></div></section>}
          {page === 'imports' && <section className="records-pane standalone" aria-label="Import history"><div className="section-heading"><h2>Import history <span>{batches.length}</span></h2><span className="muted">Atomic validation / duplicate detection</span></div><div className="table-scroll"><table><thead><tr><th>Source file</th><th>Record type</th><th>Imported</th><th>Already present</th><th>Time</th></tr></thead><tbody>{batches.map(b => <tr key={b.id}><td><span className="file-name"><FileSpreadsheet size={17} /><strong>{b.filename}</strong></span><small>Batch {b.id.slice(0, 8)}</small></td><td className="capitalize">{b.kind}</td><td>{b.insertedCount}</td><td>{b.skippedCount}</td><td>{timestamp(b.createdAt)}</td></tr>)}</tbody></table></div>{!batches.length && <Empty title="No files imported" />}<div className="table-footer"><span>Invalid files save no records.</span><span>Exact re-imports do not create another batch.</span></div></section>}
          {page === 'activity' && <section className="records-pane standalone" aria-label="Activity log"><div className="section-heading"><h2>Workspace activity <span>{events.length}</span></h2><span className="muted">Local reviewer / append-only API</span></div><div className="activity-list">{events.map(event => <article className="activity-event" key={event.id}><span className={`event-icon ${event.eventType === 'IMPORT_COMPLETED' ? '' : 'review-event'}`}>{event.eventType === 'IMPORT_COMPLETED' ? <ArrowUpFromLine size={17} /> : <History size={17} />}</span><div><div className="event-heading"><strong>{event.summary}</strong><time dateTime={event.createdAt}>{timestamp(event.createdAt)}</time></div><p>{event.actor}<span className="event-divider">/</span>{event.eventType.toLowerCase().replaceAll('_', ' ')}</p><details><summary>View recorded evidence</summary><pre>{JSON.stringify(JSON.parse(event.details), null, 2)}</pre></details></div></article>)}</div>{!events.length && <Empty title="No activity yet" />}</section>}
          {page === 'settlements' && <SettlementLab />}
          <footer className="workspace-footer"><span>ReconcileOps <b>0.2</b></span><span>Local prototype. No transactions executed. AI not connected.</span></footer>
        </>}
      </main>
    </div>
    {toast && <div className="toast" role="status"><CircleCheck size={18} /><span>{toast}</span><button className="icon-button" title="Dismiss notification" aria-label="Dismiss notification" onClick={() => setToast('')}><X size={16} /></button></div>}
    {importOpen && <ImportModal onClose={dismissImport} onImported={async batch => { await refresh(); setToast(batch.replayed ? `File already imported. ${batch.skippedCount} records recognized; no duplicates created.` : `${batch.insertedCount} records imported; ${batch.skippedCount} already present.`); setImportOpen(false); }} />}
  </div>;
}

function ReviewPanel({ row, onClose, onSaved }: { row: InvoiceCase; onClose: () => void; onSaved: (message: string) => Promise<void> }) {
  const [note, setNote] = useState('');
  const [chosen, setChosen] = useState<string[]>([]);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [mobile, setMobile] = useState(() => window.matchMedia('(max-width: 1150px)').matches);
  useEffect(() => { const query = window.matchMedia('(max-width: 1150px)'); const change = () => setMobile(query.matches); query.addEventListener('change', change); return () => query.removeEventListener('change', change); }, []);
  const dialog = useDialog(mobile, onClose);
  const act = async (action: ReviewAction, paymentIds: string[] = []) => {
    setBusy(true); setError('');
    try { await post(`/cases/${row.id}/resolve`, { action, revision: row.revision, note, paymentIds }); await onSaved('Review decision saved with before-and-after evidence.'); }
    catch (e) { setError((e as Error).message); }
    finally { setBusy(false); }
  };
  const canSave = note.trim().length >= 10 && !busy;
  return <>{mobile && <button className="review-scrim" aria-label="Close invoice review" onClick={onClose} />}<div ref={dialog} className="review-panel" role={mobile ? 'dialog' : 'complementary'} aria-modal={mobile || undefined} aria-label={`Review ${row.invoiceNumber}`}>
    <div className="review-header"><span>INVOICE REVIEW</span><button className="icon-button" title="Close invoice review" aria-label="Close invoice review" onClick={onClose}><X size={18} /></button></div>
    <div className="review-body"><div className="review-identity"><span className="document-icon"><FileSpreadsheet size={22} /></span><div><h2>{row.invoiceNumber}</h2><p>{row.customerName}</p></div></div><StatusBadge status={row.status} />
      <dl className="invoice-facts"><div><dt>Customer ID</dt><dd>{row.customerId}</dd></div><div><dt>Due date</dt><dd>{shortDate(row.dueDate)}</dd></div><div><dt>Source</dt><dd>{row.importId.slice(0,8)} / record {row.sourceRow}</dd></div></dl>
      <div className="amount-comparison"><div><span>Invoiced</span><strong>{money(row.amount, row.currency)}</strong></div><div><span>Allocated receipts</span><strong>{money(row.paidAmount, row.currency)}</strong></div><div className="difference-row"><span>Difference</span><strong className={minorUnits(row.difference) === 0n ? 'positive' : 'warning'}>{money(row.difference, row.currency)}</strong></div></div>
      <div className={`reason ${row.status === 'MATCHED' || row.status === 'RESOLVED' ? 'reason-good' : ''}`}><CircleAlert size={16} /><p>{row.reason}</p></div>
      <section className="review-section"><h3>Payment evidence <span>{row.payments.length}</span></h3>{row.payments.length ? row.payments.map(p => <div className="payment-evidence" key={p.id}><div><strong>{p.paymentNumber}</strong><span>{p.currency} / {p.customerId}{p.manual ? ' / reviewer linked' : ''}</span></div><div><strong>{money(p.amount, p.currency)}</strong><span>{shortDate(p.paidDate)}</span></div></div>) : <p className="muted">No referenced payments.</p>}</section>
      {!!row.candidates.length && <section className="review-section"><h3>Unreferenced candidates <span>{row.candidates.length}</span></h3><p className="section-caption">Same customer and currency. Not automatically matched.</p>{row.candidates.map(p => <label className="candidate" key={p.id}><input type="checkbox" checked={chosen.includes(p.id)} onChange={e => setChosen(e.target.checked ? [...chosen, p.id] : chosen.filter(id => id !== p.id))} /><span><strong>{p.paymentNumber}</strong><small>{shortDate(p.paidDate)} / {p.customerId}</small></span><strong>{money(p.amount, p.currency)}</strong></label>)}</section>}
      {row.note && <div className="accepted-note"><ShieldCheck size={16} /><div><strong>Recorded review note</strong><p>{row.note}</p></div></div>}
      {(row.candidates.length > 0 || ['PARTIAL', 'OVERPAID', 'RESOLVED'].includes(row.status) || row.payments.some(p => p.manual)) && <section className="review-section"><label className="field-label" htmlFor="review-note">Review note <span>Required for a decision</span></label><textarea id="review-note" rows={3} maxLength={1000} placeholder="Record the evidence behind your decision..." value={note} onChange={e => setNote(e.target.value)} /><span className="note-counter">{note.trim().length}/10 minimum characters</span>{error && <p className="field-error" role="alert">{error}</p>}<div className="review-actions">
        {!!row.candidates.length && <button className="button primary" disabled={!canSave || !chosen.length} onClick={() => act('LINK_PAYMENTS', chosen)}><Link2 size={15} />Link selected payments</button>}
        {['PARTIAL', 'OVERPAID'].includes(row.status) && <button className="button primary" disabled={!canSave} onClick={() => act('ACCEPT_VARIANCE')}><CheckCheck size={15} />Accept variance</button>}
        {row.status === 'RESOLVED' && <button className="button" disabled={!canSave} onClick={() => act('REOPEN')}><RefreshCw size={15} />Reopen exception</button>}
        {row.payments.some(p => p.manual) && <button className="button" disabled={!canSave} onClick={() => act('UNLINK_PAYMENTS', row.payments.filter(p => p.manual).map(p => p.id))}><Unlink2 size={15} />Undo manual links</button>}
      </div></section>}
    </div><div className="review-footer"><ShieldCheck size={14} />Review records a decision. It does not move money.</div>
  </div></>;
}

function ImportModal({ onClose, onImported }: { onClose: () => void; onImported: (batch: Batch) => Promise<void> }) {
  const [kind, setKind] = useState<'invoices' | 'payments'>('invoices');
  const [file, setFile] = useState<File | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [issues, setIssues] = useState<ImportIssue[]>([]);
  const dismiss = useCallback(() => { if (!busy) onClose(); }, [busy, onClose]);
  const ref = useDialog(true, dismiss);
  const fields = kind === 'invoices' ? ['invoice_number','customer_id','customer_name','amount','currency','due_date'] : ['payment_id','customer_id','invoice_number','amount','currency','paid_date'];
  const chooseFile = (value: File | undefined) => { setFile(value ?? null); setError(''); setIssues([]); };
  const upload = async () => {
    if (!file) return;
    if (!file.name.toLowerCase().endsWith('.csv') || file.size > 2 * 1024 * 1024) { setError('Choose a CSV file no larger than 2 MB.'); return; }
    setBusy(true); setError(''); setIssues([]);
    const data = new FormData(); data.append('file', file);
    try { await onImported(await api<Batch>('/imports/' + kind, { method: 'POST', body: data })); }
    catch (e) { setError((e as Error).message); if (e instanceof ApiError) setIssues(e.issues); }
    finally { setBusy(false); }
  };
  return <div className="modal-scrim" onClick={e => { if (e.target === e.currentTarget && !busy) onClose(); }}><div ref={ref} className="modal" role="dialog" aria-modal="true" aria-labelledby="import-title"><div className="modal-header"><div><span className="eyebrow">DATA IMPORT</span><h2 id="import-title">Import records</h2></div><button className="icon-button" title="Close import" aria-label="Close import" onClick={onClose} disabled={busy}><X size={19} /></button></div><div className="modal-body"><fieldset className="segmented"><legend className="sr-only">Record type</legend>{(['invoices','payments'] as const).map(type => <label className={kind === type ? 'checked' : ''} key={type}><input type="radio" name="kind" value={type} checked={kind === type} disabled={busy} onChange={() => { setKind(type); setError(''); setIssues([]); }} />{type === 'invoices' ? <FileSpreadsheet size={16} /> : <ArrowDownToLine size={16} />}{type === 'invoices' ? 'Invoices' : 'Payments'}</label>)}</fieldset><label className={`upload-zone ${file ? 'has-file' : ''}`} onDragOver={e => e.preventDefault()} onDrop={e => { e.preventDefault(); if (!busy) chooseFile(e.dataTransfer.files[0]); }}><input aria-label="CSV file" type="file" accept=".csv,text/csv" disabled={busy} onChange={e => chooseFile(e.target.files?.[0])} /><ArrowUpFromLine size={25} /><strong>{file ? file.name : 'Choose a CSV file'}</strong><span>{file ? `${(file.size / 1024).toFixed(1)} KB` : 'UTF-8 CSV / up to 2 MB / 5,000 records'}</span></label><div className="schema-header"><h3>Required columns</h3><a href={'/api/templates/' + kind}><ArrowDownToLine size={13} />Synthetic sample</a></div><div className="schema-fields">{fields.map(field => <code key={field}>{field}</code>)}</div><p className="import-note"><ShieldCheck size={15} />Synthetic data only in this local prototype. Invalid files save no records.</p>{error && <div className="import-errors" role="alert"><strong>{error}</strong>{issues.length > 0 && <ul>{issues.map((issue, index) => <li key={index}>Record {issue.row}: {issue.message}</li>)}</ul>}</div>}</div><div className="modal-footer"><button className="button" disabled={busy} onClick={onClose}>Cancel</button><button className="button primary" disabled={!file || busy} onClick={upload}>{busy ? <LoaderCircle className="spin" size={16} /> : <ArrowUpFromLine size={16} />}Validate and import</button></div></div></div>;
}
