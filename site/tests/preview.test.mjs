import assert from 'node:assert/strict';
import { fileURLToPath } from 'node:url';
import { preview } from 'astro';
import test from 'node:test';

test('preview serves the homepage shell and client-only Fathom island at its root', async () => {
  const server = await preview({
    root: fileURLToPath(new URL('../', import.meta.url)),
    logLevel: 'silent',
    server: { host: '127.0.0.1', port: 0 },
  });
  try {
    const response = await fetch(`http://127.0.0.1:${server.port}/`);
    assert.equal(response.status, 200);
    const html = await response.text();
    assert.match(html, /<title>PingPimp:/);
    assert.match(html, /<astro-island\b[^>]*>/);
    assert.match(html, /\bclient="only"/);
    assert.match(html, /component-url="\/_astro\/FathomSections\.[^"]+\.js"/);
  } finally {
    await server.stop();
  }
});
