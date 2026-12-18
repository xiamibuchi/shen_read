import { readFile } from 'node:fs/promises';
import { test, beforeEach } from 'node:test';
import assert from 'node:assert/strict';
import { transformSync } from 'esbuild';

const source = await readFile(new URL('../src/shelf-cache.ts', import.meta.url), 'utf8');
const js = transformSync(source, { loader: 'ts', target: 'es2022', format: 'esm' }).code;
const cache = await import(`data:text/javascript;base64,${Buffer.from(js).toString('base64')}`);
let values, writes;
beforeEach(() => {
  values = new Map(); writes = 0;
  globalThis.localStorage = { getItem: key => values.get(key) ?? null, setItem: (key, value) => { writes++; values.set(key, value); } };
});
const page = name => ({ items: [{ id: '1', name, author: '', origin: 'loc_book' }], total: 1, page: 0, pageSize: 30 });

test('cached pages and groups are isolated by paired device and query', () => {
  cache.writeShelfCache('phone A / browser', 'query A', page('A'));
  cache.writeShelfCache('phone B / browser', 'query A', page('B'));
  cache.writeShelfCache('phone A / browser', 'groups', [{ id: 1, name: 'Group' }]);
  assert.equal(cache.readShelfCache('phone A / browser', 'query A').items[0].name, 'A');
  assert.equal(cache.readShelfCache('phone B / browser', 'query A').items[0].name, 'B');
  assert.equal(cache.readShelfCache('phone A / browser', 'query B'), undefined);
  assert.equal(cache.readShelfCache('phone B / browser', 'groups'), undefined);
  assert.equal(cache.readShelfCache(undefined, 'query A'), undefined);
});

test('unchanged responses do not rewrite storage, changed responses do', () => {
  cache.writeShelfCache('scope', 'query', page('A'));
  cache.writeShelfCache('scope', 'query', page('A'));
  assert.equal(writes, 1);
  cache.writeShelfCache('scope', 'query', page('B'));
  assert.equal(writes, 2);
  assert.equal(cache.readShelfCache('scope', 'query').items[0].name, 'B');
});

test('cache bounds pages and tolerates corrupt or unavailable storage', () => {
  for (let i = 0; i < 21; i++) cache.writeShelfCache('scope', `q${i}`, page(String(i)));
  assert.equal(cache.readShelfCache('scope', 'q0'), undefined);
  assert.ok(cache.readShelfCache('scope', 'q20'));
  values.set('shenread-shelf-v1:scope', '{bad');
  assert.equal(cache.readShelfCache('scope', 'q20'), undefined);
  globalThis.localStorage = { getItem() { throw Error('disabled'); }, setItem() { throw Error('disabled'); } };
  assert.doesNotThrow(() => cache.writeShelfCache('scope', 'q', page('A')));
  assert.equal(cache.readShelfCache('scope', 'q'), undefined);
});
