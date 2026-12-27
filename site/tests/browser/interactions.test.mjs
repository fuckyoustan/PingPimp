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

async function waitForScreensHydration(page) {
  await page.locator('#screens astro-island[component-export="default"]').waitFor({ state: 'attached' });
  await page.waitForFunction(() => {
    const island = document.querySelector('#screens astro-island[component-export="default"]');
    return island && !island.hasAttribute('ssr');
  });
}

test('carousel keeps keyboard navigation working after the focused screenshot leaves view', async () => {
  const page = await browser.newPage({ viewport: { width: 390, height: 900 }, reducedMotion: 'reduce' });
  try {
    await page.goto(url, { waitUntil: 'domcontentloaded' });
    await waitForScreensHydration(page);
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
    assert.equal(await page.getByRole('link', { name: 'View all screenshots', exact: true }).count(), 1);
  } finally { await page.close(); }
});

test('carousel controls and keyboard move between the first and last screenshot groups', async () => {
  const page = await browser.newPage({ viewport: { width: 1280, height: 900 }, reducedMotion: 'reduce' });
  try {
    await page.goto(url);
    await waitForScreensHydration(page);
    const carousel = page.locator('#cv');
    await page.locator('#next').click();
    assert.equal(await page.locator('#cnt').textContent(), '2 to 4 of 6');
    await page.locator('#prev').click();
    assert.equal(await page.locator('#cnt').textContent(), '1 to 3 of 6');
    await carousel.focus();
    await page.keyboard.press('End');
    assert.equal(await page.locator('#cnt').textContent(), '4 to 6 of 6');
    await page.keyboard.press('Home');
    assert.equal(await page.locator('#cnt').textContent(), '1 to 3 of 6');
    assert.equal(await carousel.evaluate(el => el.contains(document.activeElement)), true);
  } finally { await page.close(); }
});

test('carousel drag changes the selected group without opening the viewer', async () => {
  const page = await browser.newPage({ viewport: { width: 390, height: 844 }, reducedMotion: 'reduce' });
  try {
    await page.goto(url);
    await waitForScreensHydration(page);
    const carousel = page.locator('#cv');
    await carousel.scrollIntoViewIfNeeded();
    const box = await carousel.boundingBox();
    await page.mouse.move(box.x + box.width * 0.8, box.y + 100);
    await page.mouse.down();
    await page.mouse.move(box.x + box.width * 0.2, box.y + 100, { steps: 4 });
    await page.mouse.up();
    assert.notEqual(await page.locator('#cnt').textContent(), '1 of 6');
    assert.equal(await page.locator('#vw').evaluate(el => el.open), false);
  } finally { await page.close(); }
});

test('viewer is a hydrated Framer Motion island and restores focus after Escape', async () => {
  const page = await browser.newPage({ viewport: { width: 1280, height: 900 }, reducedMotion: 'reduce' });
  try {
    await page.goto(url);
    const island = page.locator('#screens astro-island[component-export="default"]');
    await island.waitFor({ state: 'attached' });
    await page.waitForFunction(() => {
      const node = document.querySelector('#screens astro-island[component-export="default"]');
      return node && !node.hasAttribute('ssr');
    });
    const opener = page.locator('#cv .it').first();
    await opener.focus();
    await page.keyboard.press('Enter');
    const dialog = page.locator('#vw');
    await dialog.waitFor({ state: 'visible' });
    assert.equal(await dialog.evaluate(el => el.open), true);
    assert.equal(await dialog.evaluate(el => el.contains(document.activeElement)), true);
    await page.keyboard.press('ArrowRight');
    assert.equal(await page.locator('#vcount').textContent(), '2 of 6');
    await page.keyboard.press('Escape');
    await dialog.waitFor({ state: 'hidden' });
    assert.equal(await opener.evaluate(el => document.activeElement === el), true);
  } finally { await page.close(); }
});

test('viewer previous, next, thumbnail selection, and backdrop close retain labels', async () => {
  const page = await browser.newPage({ viewport: { width: 1280, height: 900 }, reducedMotion: 'reduce' });
  try {
    await page.goto(url);
    await waitForScreensHydration(page);
    await page.getByRole('link', { name: 'View all screenshots' }).click();
    const dialog = page.locator('#vw');
    assert.equal(await dialog.evaluate(el => getComputedStyle(el).borderRadius), '36px');
    assert.equal(await page.locator('#vtitle').textContent(), 'Home');
    await page.getByRole('button', { name: 'Next screenshot', exact: true }).click();
    assert.equal(await page.locator('#vtitle').textContent(), 'Tweaks');
    await page.locator('#vthumbs button').nth(4).click();
    assert.equal(await page.locator('#vtitle').textContent(), 'Apps');
    await page.locator('#vw').evaluate(el => el.dispatchEvent(new MouseEvent('click', { bubbles: true })));
    await page.locator('#vw').waitFor({ state: 'hidden' });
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

test('screenshots offer full-size links without JavaScript', async () => {
  const page = await browser.newPage({ javaScriptEnabled: false });
  try {
    await page.goto(url);
    const link = page.getByRole('link', { name: 'View all screenshots', exact: true });
    assert.equal(await link.count(), 1);
    assert.equal(await link.getAttribute('href'), await page.locator('#cv .it').first().getAttribute('href'));
    assert.equal(await page.locator('#cv .it').count(), 6);
  } finally { await page.close(); }
});

test('reduced-motion islands hydrate and viewer opens without console errors or spatial motion', async () => {
  const page = await browser.newPage({ reducedMotion: 'reduce' });
  const errors = [];
  page.on('console', message => { if (message.type() === 'error') errors.push(message.text()); });
  page.on('pageerror', error => errors.push(error.message));
  try {
    await page.goto(url);
    await waitForScreensHydration(page);
    await page.getByRole('link', { name: 'View all screenshots' }).click();
    await page.locator('#vw').waitFor({ state: 'visible' });
    assert.equal(await page.locator('#vimg').evaluate(el => getComputedStyle(el).transform), 'none');
    await page.keyboard.press('Escape');
    await page.locator('#vw').waitFor({ state: 'hidden' });
    await page.locator('#h-install').scrollIntoViewIfNeeded();
    await page.waitForFunction(() => !document.querySelector('#install astro-island[component-export="Reveal"]').hasAttribute('ssr'));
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
      assert.equal(await element.evaluate(el => {
        const reveal = el.closest('[data-motion-reveal]');
        return reveal ? getComputedStyle(reveal).opacity : '1';
      }), '1');
    }
  } finally { await page.close(); }
});

test('404 recovery content is readable without JavaScript', async () => {
  const page = await browser.newPage({ javaScriptEnabled: false });
  try {
    await page.goto(`${url}/404.html`);
    const content = page.locator('.nf-content');
    assert.equal(await content.evaluate(el => getComputedStyle(el).opacity), '1');
    assert.equal(await content.evaluate(el => getComputedStyle(el).transform), 'none');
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

test('hero headline, description, and download links become visible after hydration', async () => {
  const page = await browser.newPage();
  try {
    await page.goto(url);
    await page.waitForFunction(() => [...document.querySelectorAll('#hero [data-motion-reveal]')].every(el => Number.parseFloat(getComputedStyle(el).opacity) > .999), { timeout: 5000 });
    assert.ok(Number(await page.locator('#hero h1').evaluate(el => getComputedStyle(el).opacity)) > .999);
    assert.ok(Number(await page.locator('#hero .lead').evaluate(el => getComputedStyle(el).opacity)) > .999);
    assert.equal(await page.locator('#hero .row a').count(), 2);
  } finally { await page.close(); }
});

test('hero screenshots remain visible without JavaScript', async () => {
  const page = await browser.newPage({ javaScriptEnabled: false });
  try {
    await page.goto(url);
    const phones = page.locator('#hero .ph');
    assert.equal(await phones.count(), 3);
    for (const phone of await phones.all()) {
      assert.equal(await phone.evaluate(el => getComputedStyle(el).opacity), '1');
      assert.equal(await phone.locator('img').isVisible(), true);
    }
  } finally { await page.close(); }
});

test('hero calls to action retain button styling and touch size with and without JavaScript', async () => {
  for (const javaScriptEnabled of [false, true]) {
    const page = await browser.newPage({ javaScriptEnabled, viewport: { width: 390, height: 844 } });
    try {
      await page.goto(url);
      if (javaScriptEnabled) {
        await page.waitForFunction(() => document.querySelectorAll('#hero .row a').length === 2);
      }
      const actions = page.locator('#hero .row a');
      assert.equal(await actions.count(), 2);
      for (const action of await actions.all()) {
        assert.match(await action.getAttribute('class'), /\bbtn\b/);
        assert.ok((await action.boundingBox()).height >= 44);
      }
    } finally { await page.close(); }
  }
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

test('FAQ keeps native disclosure semantics and the open icon is not CSS-transitioned', async () => {
  const page = await browser.newPage({ reducedMotion: 'no-preference' });
  try {
    await page.goto(url);
    const disclosure = page.locator('#faq details').first();
    const summary = disclosure.locator('summary');
    await summary.click();
    assert.equal(await disclosure.evaluate(el => el.open), true);
    assert.equal(await disclosure.locator('p').isVisible(), true);
    assert.equal(await summary.locator('.ms').evaluate(el => getComputedStyle(el).transitionDuration), '0s');
    await summary.click();
    await page.waitForFunction(() => !document.querySelector('#faq details').open);
    assert.equal(await disclosure.evaluate(el => el.open), false);
  } finally { await page.close(); }
});

test('FAQ disclosure still opens natively without JavaScript', async () => {
  const page = await browser.newPage({ javaScriptEnabled: false });
  try {
    await page.goto(url);
    const disclosure = page.locator('#faq details').first();
    await disclosure.locator('summary').click();
    assert.equal(await disclosure.evaluate(el => el.open), true);
    assert.equal(await disclosure.locator('p').isVisible(), true);
  } finally { await page.close(); }
});

test('FAQ columns collapse without horizontal overflow on a phone', async () => {
  const page = await browser.newPage({ viewport: { width: 390, height: 844 } });
  try {
    await page.goto(url);
    const faq = page.locator('#faq .faqw');
    assert.ok(await faq.evaluate(el => el.getBoundingClientRect().right <= window.innerWidth));
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth));
  } finally { await page.close(); }
});

test('mobile menu opens, closes on Escape, and restores focus to its trigger', async () => {
  const page = await browser.newPage({ viewport: { width: 390, height: 844 } });
  try {
    await page.goto(url);
    const menu = page.locator('#menu');
    const links = page.getByRole('navigation', { name: 'Main' });
    await menu.click();
    assert.equal(await menu.getAttribute('aria-expanded'), 'true');
    assert.equal(await links.getByRole('link', { name: 'Features' }).isVisible(), true);
    await page.keyboard.press('Escape');
    assert.equal(await menu.getAttribute('aria-expanded'), 'false');
    assert.equal(await menu.evaluate(el => el === document.activeElement), true);
  } finally { await page.close(); }
});

test('404 shape has no endless animation or motion under reduced preference', async () => {
  const regular = await browser.newPage({ reducedMotion: 'no-preference' });
  const page = await browser.newPage({ reducedMotion: 'reduce' });
  try {
    await regular.goto(`${url}/404.html`);
    assert.equal(await regular.locator('.blob').evaluate(el => getComputedStyle(el).animationName), 'none');
    await page.goto(`${url}/404.html`);
    const blob = page.locator('.blob');
    assert.equal(await blob.evaluate(el => getComputedStyle(el).animationName), 'none');
    assert.equal(await blob.evaluate(el => getComputedStyle(el).transform), 'none');
    assert.match(await page.getByRole('link', { name: 'Back to the site' }).getAttribute('href'), /\/PingPimp\/$/);
  } finally { await regular.close(); await page.close(); }
});
