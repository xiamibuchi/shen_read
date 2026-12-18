import { readFile } from 'node:fs/promises';
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { transformSync } from 'esbuild';
const source = await readFile(new URL('../src/reading-window.ts', import.meta.url), 'utf8');
const js = transformSync(source, { loader: 'ts', target: 'es2022', format: 'esm' }).code;
const { adjacentWindow } = await import(`data:text/javascript;base64,${Buffer.from(js).toString('base64')}`);
test('screen navigation loads adjacent text windows before changing chapters', () => {
  assert.equal(adjacentWindow({ windowStart: 0, text: 'hello', chapterLength: 10 }, 1), 5);
  assert.equal(adjacentWindow({ windowStart: 5, text: 'world', chapterLength: 10 }, -1), 4);
  assert.equal(adjacentWindow({ windowStart: 5, text: 'world', chapterLength: 10 }, 1), undefined);
  assert.equal(adjacentWindow({ windowStart: 0, text: 'hello', chapterLength: 10 }, -1), undefined);
  assert.equal(adjacentWindow({ windowStart: 0, text: '', chapterLength: 10 }, 1), undefined);
});
