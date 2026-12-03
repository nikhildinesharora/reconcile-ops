"""Exercise the local, fictional three-source settlement scenario through the UI."""
import json
from pathlib import Path
from playwright.sync_api import sync_playwright, expect

root = Path(__file__).resolve().parents[1]
screens = root / '.screenshots'
screens.mkdir(exist_ok=True)
with sync_playwright() as p:
    browser = p.chromium.launch(channel='chrome', headless=True)
    page = browser.new_page(viewport={'width': 1440, 'height': 1000}, reduced_motion='reduce')
    errors = []
    page.on('pageerror', lambda error: errors.append(str(error)))
    page.on('response', lambda response: errors.append(f'{response.status}: {response.url}') if response.status >= 500 else None)
    page.goto('http://127.0.0.1:5190')
    page.get_by_role('button', name='Settlement lab', exact=True).click()
    expect(page.get_by_role('heading', name='Settlement lab', exact=True)).to_be_visible()
    page.get_by_role('button', name='Load scenario', exact=True).click()
    expect(page.get_by_role('status')).to_contain_text('new events queued')
    process = page.get_by_role('button', name='Process inbox', exact=False)
    if process.is_enabled():
        process.click()
        expect(page.get_by_role('status')).to_contain_text('Inbox processed')
    expect(page.get_by_role('button', name='BATCH-REFUND', exact=True)).to_be_visible()
    expect(page.locator('.stream-metrics').get_by_text('2', exact=True)).to_be_visible()
    page.get_by_role('button', name='BATCH-REFUND', exact=True).click()
    detail = page.get_by_role('region', name='Batch evidence BATCH-REFUND')
    expect(detail.get_by_text('$77.00', exact=True).first).to_be_visible()
    expect(detail.get_by_text('$20.00', exact=True).first).to_be_visible()
    expect(detail.get_by_text('$3.00', exact=True).first).to_be_visible()
    page.get_by_role('button', name='BATCH-FEE', exact=True).click()
    detail = page.get_by_role('region', name='Batch evidence BATCH-FEE')
    expect(detail.get_by_text('No FX spread or unreported fee is invented.', exact=False)).to_be_visible()
    expect(detail.get_by_text('9700', exact=True)).to_be_visible()
    expect(detail.get_by_text('9600', exact=True)).to_be_visible()
    page.get_by_role('button', name='BATCH-MOVEMENT', exact=True).click()
    movement = page.get_by_role('region', name='Batch evidence BATCH-MOVEMENT')
    expect(movement.get_by_text('amount_minor', exact=True)).to_be_visible()
    expect(movement.get_by_role('cell', name='4900', exact=True)).to_be_visible()
    expect(movement.get_by_role('cell', name='5000', exact=True)).to_be_visible()
    page.get_by_role('button', name='BATCH-FEE', exact=True).click()
    page.evaluate('window.scrollTo(0,0)')
    page.screenshot(path=str(screens / 'settlements-desktop.png'), full_page=True)
    page.get_by_role('button', name='BATCH-NO-REFERENCE', exact=True).click()
    expect(page.get_by_role('heading', name='Unallocated amount / date candidates')).to_be_visible()
    page.get_by_role('button', name='BATCH-CURRENCY', exact=True).click()
    expect(page.get_by_role('region', name='Batch evidence BATCH-CURRENCY').get_by_text('Not combined', exact=True).first).to_be_visible()
    page.get_by_role('button', name='BATCH-WAIT', exact=True).click()
    expect(page.get_by_role('region', name='Batch evidence BATCH-WAIT').get_by_text('awaiting bank', exact=True)).to_be_visible()
    page.get_by_label('Settlement policy clock').fill('2026-12-08')
    expect(page.get_by_role('region', name='Batch evidence BATCH-WAIT').get_by_text('missing settlement', exact=True)).to_be_visible()
    page.get_by_label('Settlement policy clock').fill('2026-12-02')
    page.get_by_role('tab', name='Dead-letter queue').click()
    expect(page.get_by_text('processor-invalid-amount', exact=True)).to_be_visible()
    page.get_by_label('Retry reason for processor-invalid-amount').fill('Synthetic retry: original evidence intentionally remains invalid.')
    page.get_by_role('button', name='Requeue original').click()
    expect(page.get_by_role('status')).to_contain_text('Original event requeued')
    page.get_by_role('button', name='Process inbox', exact=False).click()
    expect(page.get_by_text('processor-invalid-amount', exact=True)).to_be_visible()
    page.get_by_text('Normalized transport payload', exact=True).click()
    expect(page.locator('pre')).to_contain_text('12.34')
    before = page.request.get('http://127.0.0.1:5190/api/streams/queue').json()
    page.get_by_label('Bank settlement CSV').set_input_files(str(root / 'samples' / 'bank-settlements.csv'))
    expect(page.get_by_role('status')).to_contain_text('Bank file recognized')
    after = page.request.get('http://127.0.0.1:5190/api/streams/queue').json()
    assert before == after, 'Replaying identical bank rows duplicated records'
    page.get_by_role('tab', name='Settlement batches').click()
    page.get_by_role('button', name='Close batch evidence').click()
    for width in [1920, 1440, 1024, 768, 390, 320]:
        page.set_viewport_size({'width': width, 'height': 900})
        page.evaluate('() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)))')
        page.evaluate('window.scrollTo(0,0)')
        assert page.evaluate('document.documentElement.scrollWidth <= innerWidth'), f'Page overflow at {width}'
        page.screenshot(path=str(screens / f'settlements-{width}.png'), full_page=True)
    metrics = page.request.get('http://127.0.0.1:8080/actuator/prometheus')
    assert metrics.ok, metrics.status
    text = metrics.text()
    for name in ['reconcile_stream_inbox', 'reconcile_settlement_compute_seconds', 'reconcile_stream_drain_seconds']:
        assert name in text, name
    assert not errors, errors
    browser.close()
    print(json.dumps({'result': 'passed', 'checks': ['scenario', 'partial refund', 'batch totals', 'fee variance evidence',
        'ledger/processor field diff', 'unallocated candidates', 'currency isolation', 'settlement policy clock', 'dead-letter retry', 'raw evidence',
        'bank CSV replay', 'six responsive viewports', 'Prometheus metrics'], 'browser_errors': errors}))
