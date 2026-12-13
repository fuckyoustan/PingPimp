import { readFile, writeFile, rm } from 'node:fs/promises';

const publicDir = new URL('../public/', import.meta.url);
const outputDir = new URL('../dist/', import.meta.url);
let manifest;
try {
  manifest = JSON.parse(await readFile(new URL('b64/manifest.json', publicDir), 'utf8'));
} catch (error) {
  // The CI workflow may already have materialized the public icons.
  if (error.code !== 'ENOENT') throw error;
}
if (manifest) {
  for (const [name, source] of Object.entries(manifest)) {
    const encoded = await readFile(new URL(source, publicDir), 'utf8');
    await writeFile(new URL(name, outputDir), Buffer.from(encoded, 'base64'));
  }
}
// Only remove generated output; the tracked sidecars remain available for rebuilds.
await rm(new URL('b64/', outputDir), { recursive: true, force: true });
