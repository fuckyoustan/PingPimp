import assert from 'node:assert/strict';
import { readdir, readFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import test from 'node:test';

const sectionsUrl = new URL('../src/sections/', import.meta.url);

test('every section animation-name points to a keyframe declared by that section', async () => {
  const folders = await readdir(sectionsUrl, { withFileTypes: true });

  for (const folder of folders.filter(entry => entry.isDirectory())) {
    const css = await readFile(new URL(`${folder.name}/style.css`, sectionsUrl), 'utf8');
    const keyframes = new Set([...css.matchAll(/@keyframes\s+([\w-]+)/g)].map(([, name]) => name));
    const references = [...css.matchAll(/animation-name\s*:\s*([\w-]+)/g)].map(([, name]) => name);

    for (const name of references) {
      assert.ok(keyframes.has(name), `${folder.name} references missing keyframe ${name}`);
    }
  }
});
