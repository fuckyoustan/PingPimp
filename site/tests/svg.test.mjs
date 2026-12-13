import assert from 'node:assert/strict';
import { parse, stringify } from 'css-what';
import { optimize } from 'svgo';
import test from 'node:test';

test('deep selector input does not exhaust the SVG dependency parser stack', () => {
  const selector = ':is('.repeat(10000) + 'div' + ')'.repeat(10000);
  assert.equal(stringify(parse(selector)), selector);
});

test('SVG optimization still handles styles with the patched selector parser', () => {
  const svg = '<svg xmlns="http://www.w3.org/2000/svg" width="20" height="20"><style>.dot{fill:red}</style><circle class="dot" cx="10" cy="10" r="5"/></svg>';
  const result = optimize(svg);
  assert.match(result.data, /<circle\b[^>]*(?:fill="red"|style="fill:red")/);
});
