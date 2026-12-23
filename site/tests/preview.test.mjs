import assert from 'node:assert/strict';
import { fileURLToPath } from 'node:url';
import { preview } from 'astro';
import test from 'node:test';

test('preview serves the homepage shell and client-only Fathom island under the Pages base path', async () => {
  const server = await preview({
    root: fileURLToPath(new URL('../', import.meta.url)),
    logLevel: 'silent',
    server: { host: '127.0.0.1', port: 0 },
  });
  try {
    const response = await fetch(`http://127.0.0.1:${server.port}/PingPimp/`);
    assert.equal(response.status, 200);
    const html = await response.text();
    assert.match(html, /<title>PingPimp:/);
    assert.match(html, /<astro-island\b[^>]*>/);
    assert.match(html, /\bclient="only"/);
    assert.match(html, /component-url="\/PingPimp\/_astro\/FathomSections\.[^"]+\.js"/);
    const componentUrl = html.match(/component-url="([^"]+)"/)[1];
    const asset = await fetch(`http://127.0.0.1:${server.port}${componentUrl}`);
    assert.equal(asset.status, 200);
  } finally {
    await server.stop();
  }
});
