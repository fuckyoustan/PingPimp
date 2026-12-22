import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';

const sectionFiles = [
  'announcement-and-navigation/App.jsx',
  'ai-notetaking-hero/App.jsx',
  'meeting-capture-and/App.jsx',
  'move-work-forward-faster/App.jsx',
  'fathom-for-teams-and/App.jsx',
  'clarity-momentum-and-ease/App.jsx',
  'fathom-teams-work-smarter/App.jsx',
  'make-your-team-unstoppable/App.jsx',
  'works-where-you-meet/App.jsx',
  'every-team-in-flow/App.jsx',
  'start-today-for-free/App.jsx',
  'footer/App.jsx',
];

test('homepage sections contain no Fathom product copy or remote Fathom assets', async () => {
  for (const file of sectionFiles) {
    const source = await readFile(new URL(`../src/sections/${file}`, import.meta.url), 'utf8');
    assert.doesNotMatch(source, /fathom|superhuman|21st\.dev/i, `${file} still contains Fathom content`);
  }
});

test('homepage calls to action and screenshots use the existing PingPimp site', async () => {
  const source = await readFile(new URL('../src/data/site.js', import.meta.url), 'utf8');
  assert.match(source, /github\.com\/fuckyoustan\/PingPimp\/releases/);
  assert.match(source, /img\/s1\.webp/);
  assert.match(source, /img\/s6\.webp/);
});
