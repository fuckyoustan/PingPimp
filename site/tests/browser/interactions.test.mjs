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
  url = `http://127.0.0.1:${server.port}/PingPimp/`;
  browser = await chromium.launch({ executablePath: process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH || undefined });
});
after(async () => {
  await browser?.close();
  await server?.stop();
});

test('mobile navigation opens, links to PingPimp sections, and closes after selection', async () => {
  const page = await browser.newPage({ viewport: { width: 390, height: 900 } });
  try {
    await page.goto(url, { waitUntil: 'domcontentloaded' });
    await page.waitForSelector('.announcement-and-navigation-root nav');
    const menu = page.getByRole('button', { name: 'Open menu' });
    await menu.click();
    assert.equal(await page.locator('.announcement').count(), 0);
    assert.ok(await page.locator('.nav-menu').evaluate(element => Math.abs(element.getBoundingClientRect().top - 94) < 2));
    assert.equal(await page.getByRole('button', { name: 'Close menu' }).getAttribute('aria-expanded'), 'true');
    await page.waitForFunction(() => document.querySelector('.nav-menu')?.classList.contains('menu-open'));
    assert.equal(await page.locator('.nav-menu .mobile-footer .signup').isVisible(), true);
    await page.locator('.nav-menu a[href="#faq"]').click();
    await page.waitForFunction(() => !document.querySelector('.nav-menu')?.classList.contains('menu-open'));
    assert.equal(new URL(page.url()).hash, '#faq');
  } finally { await page.close(); }
});

test('meeting features carousel advances with its accessible next control', async () => {
  const page = await browser.newPage({ viewport: { width: 390, height: 900 }, reducedMotion: 'reduce' });
  try {
    await page.goto(url, { waitUntil: 'domcontentloaded' });
    const carousel = page.getByRole('navigation', { name: 'PingPimp features carousel' });
    await carousel.getByRole('button', { name: 'Next slide' }).click();
    assert.equal(await carousel.locator('[aria-current="true"]').getAttribute('aria-label'), 'Go to slide 2');
  } finally { await page.close(); }
});

test('meeting features carousel can be dragged without using its controls', async () => {
  const page = await browser.newPage({ viewport: { width: 390, height: 900 }, reducedMotion: 'reduce' });
  try {
    await page.goto(url, { waitUntil: 'networkidle' });
    const carousel = page.locator('#features .carousel');
    await carousel.scrollIntoViewIfNeeded();
    const box = await carousel.boundingBox();
    const y = box.y + Math.min(220, box.height / 2);
    const startX = box.x + box.width * 0.72;
    await page.mouse.move(startX, y);
    await page.mouse.down();
    await page.mouse.move(startX - 120, y, { steps: 6 });
    await page.mouse.up();
    await page.waitForFunction(() => document.querySelector('#features [aria-current="true"]')?.getAttribute('aria-label') === 'Go to slide 2');
    assert.equal(await page.locator('#features [aria-current="true"]').getAttribute('aria-label'), 'Go to slide 2');

    await page.mouse.move(startX, y);
    await page.mouse.down();
    await page.mouse.move(startX - 20, y, { steps: 2 });
    await page.waitForTimeout(350);
    await page.mouse.up();
    await page.waitForFunction(() => document.querySelector('#features [aria-current="true"]')?.getAttribute('aria-label') === 'Go to slide 2');
    assert.equal(await page.locator('#features [aria-current="true"]').getAttribute('aria-label'), 'Go to slide 2');
  } finally { await page.close(); }
});

test('offscreen ambient animations pause and resume when the hero returns', async () => {
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
  try {
    await page.goto(url, { waitUntil: 'domcontentloaded' });
    await page.waitForSelector('.ai-notetaking-hero-root .stars canvas');
    await page.waitForTimeout(300);
    await page.locator('.footer-root').scrollIntoViewIfNeeded();
    await page.waitForTimeout(500);
    const first = await page.locator('.ai-notetaking-hero-root .stars canvas').first().evaluate(canvas => canvas.style.transform);
    await page.waitForTimeout(400);
    const second = await page.locator('.ai-notetaking-hero-root .stars canvas').first().evaluate(canvas => canvas.style.transform);
    assert.equal(second, first, 'hero starfield kept animating offscreen');
    await page.evaluate(() => scrollTo({ top: 0, behavior: 'instant' }));
    await page.waitForFunction(previous => {
      const canvas = document.querySelector('.ai-notetaking-hero-root .stars canvas');
      return canvas && canvas.style.transform !== previous;
    }, second);
    const resumed = await page.locator('.ai-notetaking-hero-root .stars canvas').first().evaluate(canvas => canvas.style.transform);
    assert.notEqual(resumed, second, 'hero starfield did not resume when visible');
  } finally { await page.close(); }
});

test('PingPimp feature tabs update the accessible tab panel', async () => {
  const page = await browser.newPage({ viewport: { width: 390, height: 900 } });
  try {
    await page.goto(url, { waitUntil: 'domcontentloaded' });
    const merge = page.getByRole('tab', { name: 'Merge' });
    await merge.click();
    await page.waitForFunction(() => document.querySelector('#tab-Merge')?.getAttribute('aria-selected') === 'true');
    assert.equal(await merge.getAttribute('aria-selected'), 'true');
    assert.equal(await page.getByRole('tabpanel').getAttribute('aria-labelledby'), 'tab-Merge');
  } finally { await page.close(); }
});

test('community caption keeps spaces between every word', async () => {
  const page = await browser.newPage({ viewport: { width: 390, height: 900 }, reducedMotion: 'reduce' });
  try {
    await page.goto(url, { waitUntil: 'domcontentloaded' });
    const caption = page.locator('.start-today-for-free-root .caption');
    await caption.scrollIntoViewIfNeeded();
    assert.equal(await caption.getAttribute('aria-label'), 'Win the match, then tell us.');
    const wordSpacing = await caption.locator('.word').evaluateAll(words => words.map(word => word.textContent.endsWith(' ')));
    assert.deepEqual(wordSpacing, [true, true, true, true, true, false]);
  } finally { await page.close(); }
});

test('teams statistics prepare before delayed web fonts finish', async () => {
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
  try {
    await page.route('**/assets.21st.dev/**', async route => {
      await new Promise(resolve => setTimeout(resolve, 2500));
      await route.continue().catch(() => {});
    });
    await page.goto(url, { waitUntil: 'domcontentloaded' });
    await page.waitForSelector('.fathom-teams-work-smarter-root .scroll-stage');
    await page.waitForFunction(() => document.fonts.status === 'loading');
    const state = await page.locator('.fathom-teams-work-smarter-root .stat-column').first().evaluate(element => ({
      opacity: getComputedStyle(element).opacity,
      pinned: Boolean(element.closest('.pin-spacer')),
    }));
    assert.equal(state.opacity, '0');
    assert.equal(state.pinned, true);
  } finally { await page.close(); }
});

test('teams scroll pin waits for its start during fast scrolling', async () => {
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
  try {
    await page.goto(url, { waitUntil: 'networkidle' });
    await page.waitForSelector('.fathom-teams-work-smarter-root .scroll-stage');
    const start = await page.evaluate(() => {
      const stage = document.querySelector('.fathom-teams-work-smarter-root .scroll-stage');
      return stage.getBoundingClientRect().top + scrollY;
    });
    await page.evaluate(y => scrollTo({ top: y, behavior: 'instant' }), start - 650);
    await page.waitForTimeout(100);
    await page.evaluate(() => {
      window.__pinSamples = [];
      window.__samplePin = true;
      const sample = () => {
        if (!window.__samplePin) return;
        const stage = document.querySelector('.fathom-teams-work-smarter-root .scroll-stage');
        window.__pinSamples.push({ scrollY, position: getComputedStyle(stage).position });
        requestAnimationFrame(sample);
      };
      requestAnimationFrame(sample);
    });
    for (let step = 0; step < 4; step++) {
      await page.mouse.wheel(0, 200);
      await page.waitForTimeout(20);
    }
    await page.waitForTimeout(100);
    const samples = await page.evaluate(() => {
      window.__samplePin = false;
      return window.__pinSamples;
    });
    const early = samples.find(sample => sample.scrollY < start - 20 && sample.position === 'fixed');
    assert.equal(early, undefined, `teams stage pinned early: ${JSON.stringify(early)}`);
  } finally { await page.close(); }
});

test('installation accordion scrolls within its own section', async () => {
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
  try {
    await page.goto(url, { waitUntil: 'networkidle' });
    const rootStep = page.locator('#install .desktop-features').getByRole('button', { name: 'Allow root' });
    await rootStep.click();
    await page.waitForFunction(() => document.querySelector('#install .desktop-features button[aria-controls="panel-2"]')?.getAttribute('aria-expanded') === 'true');
    const withinSection = await page.locator('#install').evaluate(section => {
      const bounds = section.getBoundingClientRect();
      return bounds.top <= 0 && bounds.bottom > 0;
    });
    assert.equal(withinSection, true);
  } finally { await page.close(); }
});
