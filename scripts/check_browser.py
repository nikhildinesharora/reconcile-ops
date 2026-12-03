"""Reversible browser checks against the supplied local synthetic workspace."""
import argparse
import json
from pathlib import Path
from playwright.sync_api import sync_playwright, expect

ROOT = Path(__file__).resolve().parents[1]
parser = argparse.ArgumentParser()
parser.add_argument("--url", default="http://127.0.0.1:5190")
args = parser.parse_args()
screens = ROOT / ".screenshots"
screens.mkdir(exist_ok=True)


def no_page_overflow(page):
    if not page.evaluate("document.documentElement.scrollWidth <= window.innerWidth"):
        details = page.evaluate("""() => ({viewport:innerWidth, scroll:document.documentElement.scrollWidth,
          outliers:[...document.querySelectorAll('*')].filter(el => el.getBoundingClientRect().right > innerWidth && ['fixed','absolute'].includes(getComputedStyle(el).position)).map(el => ({tag:el.tagName, class:el.className,text:el.textContent.slice(0,60),parent:el.offsetParent?.className,right:el.getBoundingClientRect().right}))})""")
        page.screenshot(path=str(screens / "overflow.png"), full_page=True)
        raise AssertionError(json.dumps(details))


with sync_playwright() as p:
    browser = p.chromium.launch(channel="chrome", headless=True)
    context = browser.new_context(viewport={"width": 1440, "height": 1050}, reduced_motion="reduce")
    page = context.new_page()
    errors = []
    page.on("pageerror", lambda error: errors.append(str(error)))
    page.on("response", lambda response: errors.append(f"HTTP {response.status}: {response.url}") if response.status >= 500 else None)
    page.goto(args.url)
    expect(page.get_by_role("heading", name="Reconciliation", exact=True)).to_be_visible()
    expect(page.get_by_role("button", name="INV-1043", exact=True)).to_be_visible()
    no_page_overflow(page)
    page.screenshot(path=str(screens / "desktop.png"), full_page=True)

    page.get_by_role("tab", name="Needs review").click()
    assert page.locator(".invoice-table tbody tr").count() == 7
    page.get_by_role("tab", name="Matched", exact=False).click()
    assert page.locator(".invoice-table tbody tr").count() == 5
    page.get_by_role("tab", name="All invoices").click()
    page.get_by_role("combobox", name="Currency").select_option("EUR")
    expect(page.locator(".invoice-table tbody tr")).to_have_count(1)
    page.get_by_role("combobox", name="Currency").select_option("ALL")
    page.get_by_role("textbox", name="Search invoices").fill("Juniper")
    expect(page.locator(".invoice-table tbody tr")).to_have_count(1)
    page.get_by_role("textbox", name="Search invoices").fill("")

    with page.expect_download() as download:
        page.get_by_role("button", name="Export filtered invoices").click()
    exported = download.value.path().read_text(encoding="utf-8-sig")
    assert '"INV-1043"' in exported and '"Difference"' in exported

    def review(invoice):
        page.get_by_role("button", name=invoice, exact=True).click()
        return page.get_by_role("complementary", name=f"Review {invoice}")

    def note(panel):
        panel.get_by_role("textbox", name="Review note").fill("Synthetic test: reviewed the remittance evidence for this invoice.")

    panel = review("INV-1043")
    expect(panel.get_by_role("checkbox")).not_to_be_checked()
    panel.get_by_role("checkbox").check()
    note(panel)
    page.evaluate("window.scrollTo(0, 0)")
    page.screenshot(path=str(screens / "review.png"), full_page=True)
    panel.get_by_role("button", name="Link selected payments").click()
    expect(panel.locator(".status")).to_have_text("Matched")
    page.reload()
    expect(page.get_by_role("button", name="INV-1043", exact=True)).to_be_visible()
    panel = review("INV-1043")
    expect(panel.locator(".status")).to_have_text("Matched")
    note(panel)
    panel.get_by_role("button", name="Undo manual links").click()
    expect(panel.locator(".status")).to_have_text("Missing reference")
    panel.get_by_role("button", name="Close invoice review").click()

    panel = review("INV-1042")
    note(panel)
    panel.get_by_role("button", name="Accept variance").click()
    expect(panel.locator(".status")).to_have_text("Variance accepted")
    note(panel)
    panel.get_by_role("button", name="Reopen exception").click()
    expect(panel.locator(".status")).to_have_text("Partial payment")
    panel.get_by_role("button", name="Close invoice review").click()

    page.get_by_role("button", name="Import CSV").click()
    modal = page.get_by_role("dialog", name="Import records")
    modal.get_by_role("radio", name="Payments", exact=True).check()
    modal.get_by_label("CSV file").set_input_files(str(ROOT / "samples" / "invalid-payments.csv"))
    modal.get_by_role("button", name="Validate and import").click()
    expect(modal.get_by_role("alert")).to_be_visible()
    assert "Record" in modal.get_by_role("alert").inner_text()
    modal.get_by_label("CSV file").set_input_files(str(ROOT / "samples" / "payments.csv"))
    modal.get_by_role("button", name="Validate and import").click()
    expect(page.get_by_role("status")).to_contain_text("File already imported")
    expect(page.locator(".invoice-table tbody tr")).to_have_count(12)

    page.get_by_role("button", name="Payments", exact=True).click()
    expect(page.get_by_role("heading", name="Payment register")).to_be_visible()
    page.get_by_role("checkbox", name="Unlinked only").check()
    expect(page.locator("table tbody tr")).to_have_count(4)
    page.get_by_role("button", name="Imports", exact=True).click()
    expect(page.locator("table tbody tr")).to_have_count(2)
    page.get_by_role("button", name="Activity log", exact=True).click()
    expect(page.get_by_text("INV-1042: RESOLVED to PARTIAL", exact=True).first).to_be_visible()
    page.locator("details summary").first.click()
    expect(page.locator("details pre").first).to_contain_text('"before"')
    page.get_by_role("button", name="Reconciliation", exact=False).first.click()
    page.get_by_role("button", name="Run reconciliation").click()
    expect(page.get_by_role("status")).to_contain_text("Reconciliation refreshed")

    for width in [1920, 1440, 1024, 768, 390, 320]:
        page.set_viewport_size({"width": width, "height": 900})
        page.evaluate("() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)))")
        page.evaluate("window.scrollTo(0, 0)")
        no_page_overflow(page)
        page.screenshot(path=str(screens / f"workspace-{width}.png"), full_page=True)
        if width <= 1024:
            page.get_by_role("button", name="INV-1046", exact=True).click()
            review_dialog = page.get_by_role("dialog", name="Review INV-1046")
            expect(review_dialog.locator(".status")).to_have_text("Currency mismatch")
            no_page_overflow(page)
            expect(review_dialog.get_by_role('button', name='Close invoice review')).to_be_focused()
            page.screenshot(path=str(screens / f"review-{width}.png"), full_page=False)
            page.keyboard.press("Escape")
            expect(review_dialog).not_to_be_visible()
        if width < 620:
            page.get_by_role("button", name="Open navigation").click()
            page.get_by_role("button", name="Payments", exact=True).click()
            expect(page.get_by_role("heading", name="Payment register")).to_be_visible()
            no_page_overflow(page)
            page.get_by_role("button", name="Open navigation").click()
            page.get_by_role("button", name="Reconciliation", exact=False).first.click()

    assert not errors, json.dumps(errors)
    context.close()
    browser.close()
    print(json.dumps({"result": "passed", "viewports": [1920, 1440, 1024, 768, 390, 320], "browser_errors": errors,
                      "checks": ["filters", "currency", "search", "export", "link", "reload persistence", "unlink",
                                 "accept variance", "reopen", "invalid import", "idempotent import", "payment register",
                                 "import history", "audit evidence", "reconciliation run", "mobile review and navigation"]}))
