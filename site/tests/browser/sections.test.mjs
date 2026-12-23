import assert from 'node:assert/strict';
import { fileURLToPath } from 'node:url';
import { after, before, test } from 'node:test';
import { preview } from 'astro';
import { chromium } from 'playwright';

const sectionClasses = [
  'announcement-and-navigation-root',
  'ai-notetaking-hero-root',
  'meeting-capture-and-root',
  'move-work-forward-faster-root',
  'fathom-for-teams-and-root',
  'clarity-momentum-and-ease-root',
  'fathom-teams-work-smarter-root',
  'make-your-team-unstoppable-root',
  'works-where-you-meet-root',
  'every-team-in-flow-root',
  'start-today-for-free-root',
  'footer-root',
];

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

test('homepage hydrates all captured sections in the specified order', async () => {
  const page = await browser.newPage({ viewport: { width: 1440, height: 1000 } });
  try {
    await page.goto(url, { waitUntil: 'networkidle' });
    await page.waitForSelector('.footer-root', { state: 'attached' });
    const actual = await page.locator('main [class]').evaluateAll(nodes => nodes.flatMap(node => [...node.classList].filter(name => name.endsWith('-root'))));
    assert.deepEqual(actual, sectionClasses);
  } finally {
    await page.close();
  }
});

test('each captured section is isolated and renders source content', async () => {
  const page = await browser.newPage({ viewport: { width: 1440, height: 1000 } });
  try {
    await page.goto(url, { waitUntil: 'networkidle' });
    await page.waitForSelector('.footer-root', { state: 'attached' });
    const sections = await page.locator('main [class$="-root"]').evaluateAll(nodes => nodes.map(node => ({
      isolation: getComputedStyle(node).isolation,
      hasContent: node.childElementCount > 0,
    })));
    assert.equal(sections.length, 12);
    assert.ok(sections.every(section => section.isolation === 'isolate' && section.hasContent));
  } finally {
    await page.close();
  }
});

test('combined homepage has no horizontal overflow on desktop or mobile', async () => {
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
  try {
    await page.goto(url, { waitUntil: 'networkidle' });
    await page.waitForSelector('.footer-root', { state: 'attached' });

    for (const width of [1440, 390]) {
      await page.setViewportSize({ width, height: 900 });
      const dimensions = await page.evaluate(() => ({
        viewport: document.documentElement.clientWidth,
        content: document.documentElement.scrollWidth,
      }));
      assert.ok(dimensions.content <= dimensions.viewport, `horizontal overflow at ${width}px: ${JSON.stringify(dimensions)}`);
    }
  } finally {
    await page.close();
  }
});

test('PingPimp FAQ carousel includes all six original app screens and questions', async () => {
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
  try {
    await page.goto(url, { waitUntil: 'networkidle' });
    await page.waitForSelector('.footer-root', { state: 'attached' });
    assert.equal(await page.locator('#faq .slide').count(), 6);
    assert.equal(await page.locator('#faq .card-art').count(), 6);
    assert.match(await page.locator('#faq h1').innerText(), /Questions,\s*answered/);
    assert.equal(await page.locator('#faq .card-art').first().getAttribute('src'), 'img/s1.webp');
    assert.equal(await page.locator('#faq .card-art').last().getAttribute('src'), 'img/s5.webp');
  } finally {
    await page.close();
  }
});

test('hero heading uses the captured section font instead of the site display font', async () => {
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
  try {
    await page.goto(url, { waitUntil: 'networkidle' });
    await page.waitForSelector('.ai-notetaking-hero-root h1', { state: 'attached' });
    const fontFamily = await page.locator('.ai-notetaking-hero-root h1').evaluate(node => getComputedStyle(node).fontFamily);
    assert.match(fontFamily, /ai-notetaking-hero-Sora/);
  } finally {
    await page.close();
  }
});

test('hero fan uses three framed PingPimp screenshots and keeps hero links after banner removal', async () => {
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
  try {
    await page.goto(url, { waitUntil: 'networkidle' });
    assert.equal(await page.locator('.announcement').count(), 0);
    assert.equal(await page.getByText('Network tools in one app', { exact: false }).count(), 0);
    assert.equal(await page.locator('.hero .proof .logos').count(), 0);
    assert.equal(await page.locator('.hero .content a[href="https://github.com/fuckyoustan/PingPimp/releases"]').count(), 1);
    assert.equal(await page.locator('.hero .content a[href="https://github.com/fuckyoustan/PingPimp"]').count(), 1);

    for (const [width, height] of [[320, 568], [390, 844], [1440, 900]]) {
      await page.setViewportSize({ width, height });
      const fan = page.locator('.hero .art');
      const heroBounds = await page.locator('.hero').boundingBox();
      const screenshots = fan.locator('img');
      assert.deepEqual(await screenshots.evaluateAll(images => images.map(image => image.getAttribute('src'))), ['img/s2.webp', 'img/s3.webp', 'img/s1.webp']);
      const boxes = await screenshots.evaluateAll(images => images.map(image => {
        const frame = image.closest('.phone');
        const box = frame.getBoundingClientRect();
        return {left: box.left, right: box.right, top: box.top, bottom: box.bottom, z: getComputedStyle(frame).zIndex, loaded: image.complete && image.naturalWidth > 0};
      }));
      assert.ok(boxes.every(box => box.loaded), `hero screenshots failed to load at ${width}px`);
      assert.ok(boxes.every(box => box.left >= 0 && box.right <= width && box.top >= heroBounds.y && box.bottom <= heroBounds.y + heroBounds.height), `hero screenshot clipped at ${width}px: ${JSON.stringify(boxes)}`);
      assert.ok(boxes[0].right > boxes[2].left && boxes[1].left < boxes[2].right, `side screenshots should overlap the center screen: ${JSON.stringify(boxes)}`);
      assert.ok(Number(boxes[2].z) > Number(boxes[0].z) && Number(boxes[2].z) > Number(boxes[1].z), 'center Home screenshot should sit above side screenshots');
    }
  } finally {
    await page.close();
  }
});

test('desktop navigation has no leftover announcement-strip height', async () => {
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
  try {
    await page.goto(url, { waitUntil: 'networkidle' });
    const dimensions = await page.locator('#reconstruction').evaluate(header => ({
      header: header.getBoundingClientRect().height,
      nav: header.querySelector('nav').getBoundingClientRect().height,
      heroTop: document.querySelector('.hero').getBoundingClientRect().top,
    }));
    assert.equal(dimensions.header, dimensions.nav, `header retains an empty announcement gap: ${JSON.stringify(dimensions)}`);
    assert.equal(dimensions.heroTop, dimensions.nav, `hero starts below a blank band: ${JSON.stringify(dimensions)}`);
  } finally {
    await page.close();
  }
});

test('marquee uses decorative rocket marks and product screenshots keep their proportions', async () => {
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
  try {
    await page.goto(url, { waitUntil: 'networkidle' });
    const collections = page.locator('.marquee-collection');
    assert.equal(await collections.count(), 3);
    assert.equal(await collections.locator('img[src="img/network.svg"]').count(), 0);
    assert.equal(await collections.locator('svg.marquee-rocket').count(), 3);
    assert.ok(await collections.locator('svg.marquee-rocket').evaluateAll(icons => icons.every(icon => icon.getAttribute('aria-hidden') === 'true')));

    for (const width of [390, 1440]) {
      await page.setViewportSize({ width, height: 900 });
      const screenshots = page.locator('#features .slide img, #install .circle img, #install .mobile-art, #faq .card-art');
      const info = await screenshots.evaluateAll(images => images.map(image => {
        const box = image.getBoundingClientRect();
        return {loaded: image.complete && image.naturalWidth > 0, width: box.width, height: box.height, fit: getComputedStyle(image).objectFit};
      }).filter(image => image.width > 0 && image.height > 0));
      assert.ok(info.length > 0, `no product screenshots found at ${width}px`);
      assert.ok(info.every(image => image.loaded && image.width > 0 && image.height > 0), `product screenshot failed to render at ${width}px: ${JSON.stringify(info)}`);
      assert.equal(await page.locator('#install .circle img').first().evaluate(image => getComputedStyle(image).objectFit), 'contain');
      assert.equal(await page.locator('#faq .card-art').first().evaluate(image => getComputedStyle(image).objectFit), 'contain');
    }
  } finally {
    await page.close();
  }
});

test('footer download label fits inside its button at every layout width', async () => {
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
  try {
    await page.goto(url, { waitUntil: 'networkidle' });
    for (const width of [390, 1024, 1440]) {
      await page.setViewportSize({ width, height: 900 });
      const bounds = await page.locator('.footer-root .try-button').evaluate(button => {
        const label = button.querySelector('.button-text').getBoundingClientRect();
        const box = button.getBoundingClientRect();
        return {labelLeft: label.left, labelRight: label.right, buttonLeft: box.left, buttonRight: box.right};
      });
      assert.ok(bounds.labelLeft >= bounds.buttonLeft && bounds.labelRight <= bounds.buttonRight, `footer label overflows at ${width}px: ${JSON.stringify(bounds)}`);
    }
  } finally {
    await page.close();
  }
});

test('FAQ screenshot sits inside its Android frame like other mockups', async () => {
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
  try {
    await page.goto(url, { waitUntil: 'networkidle' });
    const bounds = await page.locator('#faq .card-device').first().evaluate(frame => {
      const art = frame.querySelector('.card-art').getBoundingClientRect();
      const box = frame.getBoundingClientRect();
      return {
        artLeft: art.left, artRight: art.right, artWidth: art.width,
        frameLeft: box.left, frameRight: box.right, frameWidth: box.width,
        transform: getComputedStyle(frame.querySelector('.card-art')).transform,
      };
    });
    assert.ok(bounds.artLeft >= bounds.frameLeft && bounds.artRight <= bounds.frameRight, `FAQ screenshot escapes frame: ${JSON.stringify(bounds)}`);
    assert.ok(Math.abs((bounds.artLeft + bounds.artRight) / 2 - (bounds.frameLeft + bounds.frameRight) / 2) < 2, `FAQ screenshot is off-center: ${JSON.stringify(bounds)}`);
  } finally {
    await page.close();
  }
});

test('install screens show active screenshots without the gradient box', async () => {
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
  try {
    await page.goto(url, { waitUntil: 'networkidle' });
    assert.equal(await page.locator('#install .gradient').count(), 0);
    const desktop = await page.locator('#install .install-frame.visible img').evaluate(image => ({
      opacity: Number(getComputedStyle(image).opacity),
      width: image.getBoundingClientRect().width,
      height: image.getBoundingClientRect().height,
    }));
    assert.ok(desktop.opacity > 0.9 && desktop.width > 0 && desktop.height > 0, `active install screenshot is hidden: ${JSON.stringify(desktop)}`);
    await page.setViewportSize({ width: 390, height: 900 });
    const mobile = await page.locator('#install .mobile-frame .mobile-art').first().evaluate(image => ({
      opacity: Number(getComputedStyle(image).opacity),
      width: image.getBoundingClientRect().width,
      height: image.getBoundingClientRect().height,
    }));
    assert.ok(mobile.opacity > 0.9 && mobile.width > 0 && mobile.height > 0, `mobile install screenshot is hidden: ${JSON.stringify(mobile)}`);
  } finally {
    await page.close();
  }
});

test('merge feature uses a valid merge icon', async () => {
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
  try {
    await page.goto(url, { waitUntil: 'networkidle' });
    await page.getByRole('tab', { name: 'Merge' }).click();
    await page.waitForFunction(() => document.querySelector('#tab-Merge')?.getAttribute('aria-selected') === 'true');
    const path = await page.locator('.plans-section .feature').filter({ hasText: 'Joins Wi-Fi' }).locator('svg[data-icon="merge"] path').getAttribute('d');
    assert.equal(path, 'M4 5h3a5 5 0 0 1 5 5v2M4 19h3a5 5 0 0 0 5-5v-2M12 12h8M17 9l3 3-3 3');
  } finally {
    await page.close();
  }
});

test('tuning section starts at presets without the removed intro or overview screenshot', async () => {
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
  try {
    await page.goto(url, { waitUntil: 'networkidle' });
    const section = page.locator('.make-your-team-unstoppable-root');
    assert.equal(await section.locator('.overview').count(), 0);
    assert.equal(await section.getByText('Network tuning with control').count(), 0);
    assert.equal(await section.getByText('Tweak your network. Keep control.').count(), 0);
    assert.match(await section.locator('.passage').first().getAttribute('aria-label'), /^Choose a ready-made preset/);
    assert.equal(await section.locator('.scroll-story').count(), 1);
  } finally {
    await page.close();
  }
});

test('PingPimp screenshots use consistent Android frames and network features use distinct icons', async () => {
  const page = await browser.newPage({ viewport: { width: 1440, height: 1000 } });
  try {
    await page.goto(url, { waitUntil: 'networkidle' });
    const screenshotSelectors = [
      '.ai-notetaking-hero-root .phone img',
      '#features .slide img',
      '#install .circle img',
      '#install .mobile-art',
      '#faq .card-art',
    ];
    for (const selector of screenshotSelectors) {
      const images = page.locator(selector);
      assert.ok(await images.count() > 0, `expected screenshots at ${selector}`);
      assert.ok(await images.evaluateAll(nodes => nodes.every(image => image.closest('.android-frame'))), `missing Android frame at ${selector}`);
    }

    const networkBadges = page.locator('.meet-section .badge');
    assert.equal(await networkBadges.count(), 6);
    const networkIcons = await networkBadges.locator('svg[data-icon]').evaluateAll(icons => icons.map(icon => icon.dataset.icon));
    assert.equal(new Set(networkIcons).size, 6, `network map icons should be distinct: ${networkIcons}`);
    assert.deepEqual(await networkBadges.locator('span').allTextContents(), ['Wi-Fi', 'Mobile data', 'Ethernet', 'DNS', 'TCP', 'Per-app firewall']);

    const tabs = page.getByRole('tab');
    for (let index = 0; index < await tabs.count(); index++) {
      await tabs.nth(index).click();
      const icons = page.locator('.plans-section .features svg[data-icon]');
      assert.equal(await icons.count(), 4);
      assert.equal(await page.locator('.plans-section .features img[src="img/network.svg"]').count(), 0);
      assert.ok(await icons.evaluateAll(nodes => nodes.every(icon => icon.getAttribute('aria-hidden') === 'true')));
    }
  } finally {
    await page.close();
  }
});
