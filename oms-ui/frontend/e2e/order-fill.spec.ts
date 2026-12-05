// The trader's main journey through the real UI and the running stack (SPEC-0110 AC-5, AC-6):
// enter a MARKET BUY in Order Entry, see it FILLED in the streaming Orders blotter and its fill in
// the Executions blotter. The exchange simulator fills market orders; nothing is mocked.
//
// Same instrument, account and size as the smoke scripts, so the reference data, limits and
// trading sessions of later tickets cover this test too. Override with E2E_SYMBOL, E2E_ACCOUNT,
// E2E_QTY.
import { expect, test, type Locator, type Page } from '@playwright/test';

const SYMBOL = process.env.E2E_SYMBOL ?? 'AAPL';
const ACCOUNT = process.env.E2E_ACCOUNT ?? 'ACC-SMOKE';
const QTY = process.env.E2E_QTY ?? '10';

/** How long the fill may take after submitting (AC-5). */
const FILL_WITHIN_MS = 30_000;

// AG Grid selectors, kept in one place: a row is keyed by the blotter's getRowId (services/rowId.ts),
// Order rows by orderId and Execution rows by "<orderId>|<execId>".
const orderRow = (page: Page, orderId: string): Locator =>
  page.locator(`.ag-row[row-id="${orderId}"]`).filter({ visible: true });
const orderCell = (page: Page, orderId: string, colId: string): Locator =>
  orderRow(page, orderId).locator(`[col-id="${colId}"]`);
const executionRows = (page: Page, orderId: string): Locator =>
  page.locator(`.ag-row[row-id^="${orderId}|"]`).filter({ visible: true });

test('MARKET BUY order fills and appears in both blotters', async ({ page }) => {
  let clOrdId = '';
  let orderId = '';
  let submittedAt = 0;

  await test.step('open the UI', async () => {
    await page.goto('/');
    await page.getByRole('button', { name: 'Order Entry', exact: true }).click();
    await expect(page.getByRole('button', { name: 'Submit order' }), 'Order Entry tab did not open').toBeVisible();
  });

  await test.step('enter the order', async () => {
    await page.locator('#oe-symbol').fill(SYMBOL);
    await page.locator('#oe-side').selectOption('BUY');
    await page.locator('#oe-ordType').selectOption('MARKET');
    await page.locator('#oe-orderQty').fill(QTY);
    await page.locator('#oe-account').fill(ACCOUNT);
    // Time in force stays DAY and Destination stays empty: a market order to the default venue.
  });

  await test.step('submit', async () => {
    const submitted = page.waitForRequest(
      (r) => r.method() === 'POST' && r.url().endsWith('/api/command/execute'),
    );
    await page.getByRole('button', { name: 'Submit order' }).click();
    clOrdId = (await submitted).postDataJSON().order.clOrdId;
    submittedAt = Date.now();
    expect(clOrdId, 'the UI did not generate a clOrdId').toMatch(/^UI-/);

    const banner = page.getByRole('status').filter({ hasText: /Order \S+ created/ });
    await expect(banner, `order ${clOrdId} was not created`).toBeVisible();
    orderId = (await banner.innerText()).match(/Order (\S+) created/)![1];
  });

  await test.step(`order ${clOrdId || '<clOrdId>'} FILLED in Orders blotter`, async () => {
    await page.getByRole('button', { name: 'View in Orders' }).click();
    await expect(orderCell(page, orderId, 'clOrdId'), `order ${clOrdId} not in Orders blotter`).toHaveText(clOrdId);
    await expect(orderCell(page, orderId, 'state'), `order ${clOrdId} not FILLED`).toHaveText(/FILLED/i);

    // cumQty is not a default column, and a fresh browser has no saved column choice: read it
    // from the detail view, in its Execution section (collapsed until opened).
    await orderCell(page, orderId, 'clOrdId').dblclick();
    const details = page.getByRole('dialog');
    const section = details.locator('.detail-section').filter({ has: page.locator('h4', { hasText: /^Execution$/ }) });
    await expect(section, `order ${clOrdId} details have no Execution section`).toBeVisible();
    if (await section.evaluate((el) => el.classList.contains('collapsed'))) {
      await section.locator('.section-header').click();
    }
    const cumQty = section
      .locator('.field-row')
      .filter({ has: page.locator('.field-label', { hasText: /^Cumulative Qty$/ }) });
    await expect(cumQty.locator('.field-value'), `order ${clOrdId} cumQty not ${QTY}`).toHaveText(
      new RegExp(`^${QTY.replace('.', '\\.')}(\\.0+)?$`),
    );
    await details.getByRole('button', { name: 'Close details' }).click();
  });

  await test.step(`execution for order ${clOrdId || '<clOrdId>'} in Executions blotter`, async () => {
    await page.getByRole('button', { name: 'Executions', exact: true }).click();
    await expect(executionRows(page, orderId).first(), `no execution for order ${clOrdId}`).toBeVisible();
  });

  expect(Date.now() - submittedAt, `order ${clOrdId} took longer than 30 s to fill`).toBeLessThanOrEqual(
    FILL_WITHIN_MS,
  );
});
