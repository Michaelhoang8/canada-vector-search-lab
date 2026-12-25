import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { SIZE, all, find } from './walk.js';

const read = (name) => readFileSync(new URL(name, import.meta.url), 'utf8');
const before = read('index.html');
await import('./build.mjs');
const points = new Int8Array(readFileSync(new URL('points.bin', import.meta.url)));
const map = JSON.parse(read('map.json')), R = JSON.parse(read('results.json')), pages = JSON.parse(read('pages.json'));
const point = (id) => points.subarray(id * SIZE, (id + 1) * SIZE);

test('it walks the same way as the Java program', () => {
  for (const [id, width, looked, nearest, path] of R.samples) {
    const got = find(points, map, point(id), 10, width + 1, (i) => i !== id);
    assert.equal(got.looked, looked);
    assert.deepEqual(got.nearest.map((m) => m.id), nearest);
    assert.deepEqual(got.path, path);
  }
});

test('nobody is out of reach', () => {
  const reached = new Set([map.entry]), todo = [map.entry];
  while (todo.length) for (const id of map.layers[0][todo.pop()]) if (!reached.has(id)) reached.add(id), todo.push(id);
  // A few pages are exact copies of others, and can be left with no way in.
  assert.ok(reached.size > 0.99 * pages.titles.length, `${reached.size} of ${pages.titles.length}`);
});

test('nobody knows too many others, or themselves', () => {
  map.layers[0].forEach((list, id) => assert.ok(list.length <= 24 && !list.includes(id) && new Set(list).size === list.length));
  for (const layer of map.layers.slice(1)) for (const list of Object.values(layer)) assert.ok(list.length <= 12);
});

test('keeping more places open finds more', () => {
  const found = R.widths.map((w) => w.found);
  assert.deepEqual(found, [...found].sort((a, b) => a - b));
  const query = pages.questions[0].vector;
  assert.deepEqual(find(points, map, query, 10, 6000).nearest, all(points, query, 10));
});

test('the committed page is current', () => assert.equal(read('index.html'), before));
