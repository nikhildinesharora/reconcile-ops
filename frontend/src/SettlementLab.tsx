import { useCallback, useEffect, useRef, useState } from 'react';
import { ArrowDownToLine, ArrowUpFromLine, ChevronRight, CircleAlert, Database, FileJson2, Play, RefreshCw, X } from 'lucide-react';
import { api, post } from './api';
import { money, timestamp } from './format';
import './settlements.css';

type Evidence = { eventId: string; source: 'LEDGER' | 'PROCESSOR' | 'BANK'; key: string; paymentId: string; kind: string; batchId: string; currency: string; amountMinor: number; feeMinor: number; occurredAt: string; revision: number; status: string; memo: string };
type Break = { code: string; field: string; expected: string; actual: string; explanation: string };
type Batch = { batchId: string; currency: string; status: string; expectedNetMinor: string | null; bankNetMinor: string | null; varianceMinor: string | null; chargeMinor: string | null; refundMinor: string | null; feeMinor: string | null; expectedSettlementDate: string; breaks: Break[]; diffs: { movementId: string; field: string; ledger: string; processor: string }[]; evidence: Evidence[]; candidates: Evidence[] };
type Report = { asOf: string; inputEvents: number; currentRecords: number; matchedBatches: number; openBatches: number; batches: Batch[] };
type Event = { id: string; source: string; externalId: string; status: string; errorMessage: string; attempts: number; receivedAt: string; payload: string };
type Queue = { pending: number; processed: number; rejected: number };
type Tab = 'batches' | 'inbox' | 'rejected';
const label = (value: string) => value.toLowerCase().replaceAll('_', ' ');
export function minorMoney(value: string | null, currency: string) {
  if (value === null || currency === 'MIXED') return 'Not combined';
  const amount = BigInt(value), absolute = amount < 0n ? -amount : amount;
  return money(`${amount < 0n ? '-' : ''}${absolute / 100n}.${String(absolute % 100n).padStart(2, '0')}`, currency);
}

export default function SettlementLab() {
  const [asOf, setAsOf] = useState('2026-12-02');
  const [report, setReport] = useState<Report | null>(null);
  const [events, setEvents] = useState<Event[]>([]);
  const [rejected, setRejected] = useState<Event[]>([]);
  const [queue, setQueue] = useState<Queue>({ pending: 0, processed: 0, rejected: 0 });
  const [tab, setTab] = useState<Tab>('batches');
  const [selected, setSelected] = useState<string | null>(null);
  const [error, setError] = useState('');
  const [message, setMessage] = useState('');
  const [busy, setBusy] = useState(false);
  const file = useRef<HTMLInputElement>(null);
  const refreshSequence = useRef(0);
  const refresh = useCallback(async () => {
    const sequence = ++refreshSequence.current;
    const [r, e, q, dead] = await Promise.all([api<Report>(`/streams/settlements?asOf=${asOf}`), api<Event[]>('/streams/events'), api<Queue>('/streams/queue'), api<Event[]>('/streams/events?status=REJECTED')]);
    if (sequence !== refreshSequence.current) return;
    setReport(r); setEvents(e); setQueue(q); setRejected(dead); setError('');
  }, [asOf]);
  useEffect(() => { refresh().catch(e => setError((e as Error).message)); }, [refresh]);
  const run = async <T,>(url: string, success: string | ((result: T) => string), body?: unknown) => {
    setBusy(true); setError(''); setMessage('');
    try { const result = await post<T>(url, body); await refresh(); setMessage(typeof success === 'string' ? success : success(result)); }
    catch (e) { setError((e as Error).message); }
    finally { setBusy(false); }
  };
  const upload = async (chosen: File | undefined) => {
    if (!chosen) return;
    setBusy(true); setError(''); setMessage('');
    try {
      if (chosen.size > 2 * 1024 * 1024) throw new Error('Bank CSV must be no larger than 2 MiB.');
      const data = new FormData(); data.append('file', chosen);
      const receipts = await api<{ replayed: boolean }[]>('/streams/bank-csv', { method: 'POST', body: data });
      await refresh(); setMessage(`Bank file recognized: ${receipts.filter(r => !r.replayed).length} new events queued; ${receipts.filter(r => r.replayed).length} already present.`);
    } catch (e) { setError((e as Error).message); }
    finally { setBusy(false); if (file.current) file.current.value = ''; }
  };
  const row = report?.batches.find(b => b.batchId === selected);
  const shown = tab === 'rejected' ? rejected : events;
  return <section className="settlement-lab" aria-label="Three-way settlement lab">
    <div className="stream-toolbar">
      <label className="as-of">Policy clock <input type="date" aria-label="Settlement policy clock" value={asOf} disabled={busy} onChange={e => { if (e.target.value) setAsOf(e.target.value); }} /></label>
      <div className="stream-actions"><button className="button" disabled={busy} onClick={() => run<{ replayed: boolean }[]>('/streams/demo', rows => `Synthetic scenario: ${rows.filter(r => !r.replayed).length} new events queued; ${rows.filter(r => r.replayed).length} already present.`)}><Database size={16} />Load scenario</button>
        <button className="button primary" disabled={busy || !queue.pending} onClick={() => run('/streams/drain', 'Inbox processed. Reconciliation evidence refreshed.')}><Play size={16} />Process inbox{queue.pending ? ` (${queue.pending})` : ''}</button>
        <button className="icon-button" title="Refresh settlement evidence" aria-label="Refresh settlement evidence" disabled={busy} onClick={() => refresh().catch(e => setError(e.message))}><RefreshCw size={17} /></button></div>
    </div>
    {error && <div className="error-banner" role="alert"><CircleAlert size={18} /><span>{error}</span><button className="icon-button" aria-label="Dismiss settlement error" onClick={() => setError('')}><X size={16} /></button></div>}
    {message && <p className="stream-message" role="status">{message}</p>}
    <div className="stream-metrics"><div><span>Current source records</span><strong>{report?.currentRecords ?? 0}</strong></div><div><span>Matched batches</span><strong>{report?.matchedBatches ?? 0}</strong></div><div><span>Open batches</span><strong>{report?.openBatches ?? 0}</strong></div><div><span>Rejected events</span><strong>{queue.rejected}</strong></div></div>
    <div className="tabs" role="tablist" aria-label="Settlement views">{(['batches', 'inbox', 'rejected'] as Tab[]).map(t => <button key={t} role="tab" aria-selected={tab === t} className={tab === t ? 'selected' : ''} onClick={() => setTab(t)}>{t === 'batches' ? 'Settlement batches' : t === 'inbox' ? 'Event inbox' : 'Dead-letter queue'}</button>)}</div>
    {tab === 'batches' ? <>
      <div className="table-scroll stream-table"><table><thead><tr><th>Batch</th><th>Currency</th><th className="numeric">Expected net</th><th className="numeric">Bank net</th><th className="numeric">Variance</th><th>Status</th></tr></thead><tbody>{report?.batches.map(b => <tr key={b.batchId} className={selected === b.batchId ? 'selected-row' : ''}>
        <td><button className="batch-link" onClick={() => setSelected(b.batchId)}>{b.batchId}<ChevronRight size={14} /></button><small>{b.evidence.length} source records</small></td><td>{b.currency}</td><td className="numeric">{minorMoney(b.expectedNetMinor, b.currency)}</td><td className="numeric">{minorMoney(b.bankNetMinor, b.currency)}</td><td className="numeric">{minorMoney(b.varianceMinor, b.currency)}</td><td><span className={`stream-status ${b.status === 'MATCHED' ? 'stream-good' : ''}`}>{label(b.status)}</span></td>
      </tr>)}</tbody></table></div>
      {!report?.batches.length && <div className="empty"><Database size={30} /><h3>No settlement evidence</h3></div>}
      {row && <section className="batch-detail" aria-label={`Batch evidence ${row.batchId}`}><div className="section-heading"><h2>{row.batchId}</h2><button className="icon-button" title="Close batch evidence" aria-label="Close batch evidence" onClick={() => setSelected(null)}><X size={18} /></button></div>
        <dl className="batch-equation"><div><dt>Processor charges</dt><dd>{minorMoney(row.chargeMinor, row.currency)}</dd></div><div><dt>Partial refunds</dt><dd>{minorMoney(row.refundMinor, row.currency)}</dd></div><div><dt>Reported fees</dt><dd>{minorMoney(row.feeMinor, row.currency)}</dd></div><div><dt>Expected bank net</dt><dd>{minorMoney(row.expectedNetMinor, row.currency)}</dd></div></dl>
        {row.breaks.map((b, i) => <div className="break-row" key={i}><strong>{label(b.code)}</strong><p>{b.explanation}</p><dl className="diff-pair"><div><dt>Expected / {b.field}</dt><dd>{b.expected}</dd></div><div><dt>Observed</dt><dd>{b.actual}</dd></div></dl></div>)}
        {!!row.diffs.length && <div className="table-scroll stream-table"><table><thead><tr><th>Movement / field</th><th>Internal ledger</th><th>Processor</th></tr></thead><tbody>{row.diffs.map(d => <tr key={d.movementId + d.field}><td>{d.movementId}<small>{d.field}</small></td><td>{d.ledger}</td><td>{d.processor}</td></tr>)}</tbody></table></div>}
        <div className="table-scroll stream-table"><table><thead><tr><th>Source / object</th><th>State</th><th className="numeric">Amount</th><th className="numeric">Fee</th><th>Revision</th><th>Time (UTC)</th></tr></thead><tbody>{row.evidence.map(e => <tr key={e.eventId}><td><span className={`source-label source-${e.source.toLowerCase()}`}>{e.source}</span><strong>{e.key}</strong><small>{e.kind} / {e.paymentId || e.batchId || 'No reference'}</small></td><td>{label(e.status)}</td><td className="numeric">{minorMoney(String(e.amountMinor), e.currency)}</td><td className="numeric">{minorMoney(String(e.feeMinor), e.currency)}</td><td>{e.revision}</td><td>{e.occurredAt.replace('T',' ').replace('Z','')}</td></tr>)}</tbody></table></div>
        {!!row.candidates.length && <div className="candidate-evidence"><h3>Unallocated amount / date candidates</h3>{row.candidates.map(c => <p key={c.eventId}>{c.key} / {minorMoney(String(c.amountMinor), c.currency)} / {c.occurredAt.slice(0, 10)}</p>)}</div>}
      </section>}
    </> : <div className="stream-events">{shown.map(e => <article key={e.id} className="stream-event"><div className="event-heading"><strong><FileJson2 size={16} />{e.externalId}</strong><span className={`stream-status ${e.status === 'PROCESSED' ? 'stream-good' : ''}`}>{label(e.status)}</span></div><p>{e.source} / attempts {e.attempts} / {timestamp(e.receivedAt)}</p>{e.errorMessage && <p className="stream-rejection">{e.errorMessage}</p>}<details><summary>Normalized transport payload</summary><pre>{JSON.stringify(JSON.parse(e.payload), null, 2)}</pre></details>{e.status === 'REJECTED' && <RetryEvent event={e} busy={busy} onRetry={(note) => run(`/streams/events/${e.id}/retry`, 'Original event requeued without changing its payload.', { note })} />}</article>)}{!shown.length && <div className="empty"><h3>{tab === 'rejected' ? 'No rejected events' : 'Inbox is empty'}</h3></div>}<p className="muted">Latest 250 transport events</p></div>}
    <div className="stream-bottom"><input ref={file} type="file" accept=".csv,text/csv" className="sr-only" aria-label="Bank settlement CSV" onChange={e => upload(e.target.files?.[0])} /><button className="button" disabled={busy} onClick={() => file.current?.click()}><ArrowUpFromLine size={16} />Import bank CSV</button><a href="/api/streams/bank-sample" className="button"><ArrowDownToLine size={16} />Bank sample</a><a href="http://127.0.0.1:8080/actuator/prometheus" className="stream-metrics-link" target="_blank" rel="noreferrer">Prometheus metrics</a></div>
  </section>;
}
function RetryEvent({ event, busy, onRetry }: { event: Event; busy: boolean; onRetry: (note: string) => Promise<void> }) {
  const [note, setNote] = useState('');
  return <div className="retry-event"><label>Retry reason<input aria-label={`Retry reason for ${event.externalId}`} maxLength={1000} value={note} onChange={e => setNote(e.target.value)} /></label><button className="button" disabled={busy || note.trim().length < 10} onClick={() => onRetry(note)}><RefreshCw size={15} />Requeue original</button></div>;
}
