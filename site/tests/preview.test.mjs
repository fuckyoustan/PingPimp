import assert from 'node:assert/strict';
import { fileURLToPath } from 'node:url';
import { preview } from 'astro';
import test from 'node:test';

test('preview serves the homepage at its advertised root', async () => {
  const server = await preview({
    root: fileURLToPath(new URL('../', import.meta.url)),
    logLevel: 'silent',
    server: { host: '127.0.0.1', port: 0 },
  });
  try {
    const response = await fetch(`http://127.0.0.1:${server.port}/`);
    assert.equal(response.status, 200);
    assert.match(await response.text(), /id="screens"/);
  } finally {
    await server.stop();
  }
});
