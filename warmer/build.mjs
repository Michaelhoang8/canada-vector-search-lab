// Pack the page into one file that opens anywhere: node warmer/build.mjs
import { readFileSync, writeFileSync } from 'node:fs';

const at = (name) => new URL(name, import.meta.url);
const text = (name) => readFileSync(at(name), 'utf8').replaceAll('\r\n', '\n');
const base64 = (name) => readFileSync(at(name)).toString('base64');

let page = text('page/source.html');
const { pages, widths } = JSON.parse(text('results.json'));
for (const [key, value] of Object.entries({
  '@@SHOW@@': base64('page/Crisis.woff2'),
  '@@TEXT@@': base64('page/Onest.woff2'),
  '@@POINTS@@': base64('points.bin'),
  '@@DATA@@': `{"pages":${text('pages.json').trim()},"map":${text('map.json').trim()},"score":${JSON.stringify({ pages, widths })}}`.replaceAll('<', '\\u003c'),
  '@@CODE@@': (text('walk.js') + text('page/page.js')).replace(/^export /gm, ''),
}))
  page = page.replace(key, () => value);
writeFileSync(at('index.html'), page);
