import assert from 'node:assert/strict';
import { readFile, access } from 'node:fs/promises';
import test from 'node:test';

const output = new URL('../dist/', import.meta.url);

test('the build includes every icon advertised in the document head', async () => {
  const html = await readFile(new URL('index.html', output), 'utf8');
  const icons = [...html.matchAll(/<link\b[^>]*rel="(?:icon|apple-touch-icon)"[^>]*href="([^"]+)"/g)];
  assert.equal(icons.length, 3);
  for (const [, href] of icons) {
    await access(new URL(href, output));
  }
});

test('the build does not publish the base64 source sidecars', async () => {
  await assert.rejects(access(new URL('b64/manifest.json', output)), { code: 'ENOENT' });
});

test('the homepage server-renders scroll-reveal content from its motion island', async () => {
  const html = await readFile(new URL('index.html', output), 'utf8');
  assert.match(html, /data-motion-reveal="true"/);
});

test('the 404 recovery link returns to the website and its skip link reaches content', async () => {
  const html = await readFile(new URL('404.html', output), 'utf8');
  const button = html.match(/<a\b(?=[^>]*class="btn p")(?=[^>]*href="([^"]+)")[^>]*>/);
  assert.ok(button);
  assert.equal(new URL(button[1]).hostname, new URL(html.match(/rel="canonical" href="([^"]+)"/)[1]).hostname);
  assert.match(html, /<main\b[^>]*id="main"/);
});
