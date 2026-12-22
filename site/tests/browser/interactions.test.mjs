import assert from 'node:assert/strict';
import { fileURLToPath } from 'node:url';
import { after, before, test } from 'node:test';
import { preview } from 'astro';
import { chromium } from 'playwright';

let server;
let browser;
let url;
before(async () => {
  server = await preview({ root: fileURLToPath(new URL('../../', import.meta.url)), logLevel: 'silent', server: { host: '127.0.0.1', port: 0 } });
  url = `http://127.0.0.1:${server.port}`;
  browser = await chromium.launch({ executablePath: process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH || undefined });
});
after(async () => {
  await browser?.close();
  await server?.stop();
});

test('carousel keeps keyboard navigation working after the focused screenshot leaves view', async () => {
  const page = await browser.newPage({ viewport: { width: 390, height: 900 }, reducedMotion: 'reduce' });
  try {
    await page.goto(url, { waitUntil: 'domcontentloaded' });
    await page.locator('#cv .lg').first().focus();
    await page.keyboard.press('ArrowRight');
    await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))));
    assert.equal(await page.locator('#cv').evaluate(el => el.contains(document.activeElement)), true);
    await page.keyboard.press('ArrowRight');
    assert.equal(await page.locator('#cnt').textContent(), '3 of 6');
  } finally { await page.close(); }
});

test('mobile navigation links remain available without JavaScript', async () => {
  const page = await browser.newPage({ viewport: { width: 390, height: 900 }, javaScriptEnabled: false });
  try {
    await page.goto(url, { waitUntil: 'domcontentloaded' });
    assert.equal(await page.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: 'Features' }).isVisible(), true);
  } finally { await page.close(); }
});

test('mobile screenshot viewer control has an accessible name', async () => {
  const page = await browser.newPage({ viewport: { width: 390, height: 900 } });
  try {
    await page.goto(url, { waitUntil: 'domcontentloaded' });
    assert.equal(await page.getByRole('button', { name: 'View all screenshots', exact: true }).count(), 1);
  } finally { await page.close(); }
});

test('the React motion island hydrates without browser console errors', async () => {
  const page = await browser.newPage();
  const errors = [];
  page.on('console', message => { if (message.type() === 'error') errors.push(message.text()); });
  page.on('pageerror', error => errors.push(error.message));
  try {
    await page.goto(url, { waitUntil: 'domcontentloaded' });
    await page.locator('[data-motion-smoke="hydrated"]').waitFor({ state: 'attached' });
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});
