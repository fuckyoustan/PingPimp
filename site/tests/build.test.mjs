import assert from 'node:assert/strict';
import { readFile, access, readdir } from 'node:fs/promises';
import test from 'node:test';

const output = new URL('../dist/', import.meta.url);
const source = new URL('../src/', import.meta.url);

async function readStyles(directory) {
  const styles = [];
  for (const entry of await readdir(directory, { withFileTypes: true })) {
    const path = new URL(`${entry.name}${entry.isDirectory() ? '/' : ''}`, directory);
    if (entry.isDirectory()) styles.push(...await readStyles(path));
    else if (entry.name.endsWith('.css')) styles.push({ path: path.href, css: await readFile(path, 'utf8') });
    else if (entry.name.endsWith('.astro')) {
      const html = await readFile(path, 'utf8');
      for (const [, css] of html.matchAll(/<style\b[^>]*>([\s\S]*?)<\/style>/gi)) styles.push({ path: path.href, css });
    }
  }
  return styles;
}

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

test('site CSS source contains no keyframes, active animations, or non-color transitions', async () => {
  const styles = await readStyles(source);
  const colorProperties = new Set(['color', 'background-color', 'border-color', 'outline-color', 'text-decoration-color', 'fill', 'stroke']);
  for (const { path, css: rawCss } of styles) {
    const css = rawCss.replace(/\/\*[\s\S]*?\*\//g, '');
    assert.doesNotMatch(css, /@keyframes\b/i, `keyframes remain in ${path}`);
    for (const [, value] of css.matchAll(/\banimation(?:-[\w-]+)?\s*:\s*([^;}]+)(?=[;}])/gi)) {
      assert.equal(value.replace(/\s+/g, '').toLowerCase(), 'none!important', `active animation remains in ${path}`);
    }
    for (const [, property, value] of css.matchAll(/\b(transition(?:-[\w-]+)?)\s*:\s*([^;}]+)(?=[;}])/gi)) {
      const normalized = value.replace(/\s+/g, '').toLowerCase();
      if (property.toLowerCase() === 'transition-duration' && normalized === '.01ms!important') continue;
      if (property.toLowerCase() === 'transition-delay' && normalized === '0s!important') continue;
      const properties = property.toLowerCase() === 'transition-property'
        ? value.split(',').map(item => item.trim().toLowerCase())
        : value.split(',').map(item => item.trim().split(/\s+/)[0].toLowerCase());
      assert.ok(properties.length && properties.every(item => colorProperties.has(item)), `non-color CSS transition (${property}: ${value.trim()}) remains in ${path}`);
    }
  }
});
