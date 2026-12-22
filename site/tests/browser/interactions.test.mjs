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

test('Framer Motion section island hydrates without browser console errors', async () => {
  const page = await browser.newPage();
  const errors = [];
  page.on('console', message => { if (message.type() === 'error') errors.push(message.text()); });
  page.on('pageerror', error => errors.push(error.message));
  try {
    await page.goto(url, { waitUntil: 'domcontentloaded' });
    await page.locator('#h-install').scrollIntoViewIfNeeded();
    await page.waitForFunction(() => {
      const island = document.querySelector('#install astro-island[component-export="Reveal"]');
      return island && !island.hasAttribute('ssr');
    });
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});

test('below-fold content stays readable without JavaScript', async () => {
  const page = await browser.newPage({ javaScriptEnabled: false });
  try {
    await page.goto(url);
    for (const selector of ['#h-features', '#h-install', '#h-community', '.spec']) {
      const element = page.locator(selector).first();
      assert.equal(await element.isVisible(), true);
      assert.equal(await element.evaluate(el => getComputedStyle(el).opacity), '1');
    }
  } finally { await page.close(); }
});

test('section fades and grouped facts reveal on scroll with Framer Motion', async () => {
  const page = await browser.newPage({ viewport: { width: 1280, height: 720 }, reducedMotion: 'no-preference' });
  try {
    await page.goto(url);
    const reveal = page.locator('#install [data-motion-reveal]');
    await reveal.waitFor({ state: 'attached', timeout: 5000 });
    await page.waitForFunction(() => getComputedStyle(document.querySelector('#install [data-motion-reveal]')).opacity === '0');
    await reveal.scrollIntoViewIfNeeded();
    await page.waitForFunction(() => getComputedStyle(document.querySelector('#install [data-motion-reveal]')).opacity === '1');
    const group = page.locator('[data-motion-stagger]').first();
    await group.scrollIntoViewIfNeeded();
    await page.waitForFunction(() => [...document.querySelectorAll('.spec')].every(el => getComputedStyle(el).opacity === '1'));
  } finally { await page.close(); }
});

test('motion links preserve navigation and animate hover without CSS transitions', async () => {
  const page = await browser.newPage({ reducedMotion: 'no-preference' });
  try {
    await page.goto(url);
    const link = page.locator('#community a').first();
    await link.scrollIntoViewIfNeeded();
    const href = await link.getAttribute('href');
    assert.ok(href.startsWith('https://'));
    assert.ok((await link.innerText()).trim());
    await link.hover();
    await page.waitForFunction(() => getComputedStyle(document.querySelector('#community a')).transform !== 'none');
    assert.equal(await link.evaluate(el => getComputedStyle(el).transitionDuration), '0s');
  } finally { await page.close(); }
});

test('hero phone pop toggles accessibly and settles on Escape or outside press', async () => {
  const page = await browser.newPage({ viewport: { width: 1280, height: 900 }, reducedMotion: 'no-preference' });
  try {
    await page.goto(url);
    const phone = page.locator('#hero .ph').nth(1);
    await phone.evaluate(el => el.click());
    assert.equal(await phone.getAttribute('aria-pressed'), 'true');
    await page.keyboard.press('Escape');
    assert.equal(await phone.getAttribute('aria-pressed'), 'false');
    await phone.evaluate(el => el.click());
    assert.equal(await phone.getAttribute('aria-pressed'), 'true');
    await page.evaluate(() => document.body.dispatchEvent(new PointerEvent('pointerdown', { bubbles: true })));
    assert.equal(await phone.getAttribute('aria-pressed'), 'false');
  } finally { await page.close(); }
});

test('hero pop has no transform under reduced motion', async () => {
  const page = await browser.newPage({ viewport: { width: 390, height: 844 }, reducedMotion: 'reduce' });
  try {
    await page.goto(url);
    const phone = page.locator('#hero .ph').nth(1);
    const restingTransform = await phone.evaluate(el => getComputedStyle(el).transform);
    await phone.evaluate(el => el.click());
    assert.equal(await phone.getAttribute('aria-pressed'), 'true');
    assert.deepEqual(await phone.evaluate(el => [el.style.getPropertyValue('--pk'), el.style.getPropertyValue('--pz'), el.style.getPropertyValue('--prx')]), ['', '', '']);
    assert.equal(await phone.evaluate(el => getComputedStyle(el).transform), restingTransform);
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth));
  } finally { await page.close(); }
});
