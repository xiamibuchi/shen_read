import { readFile } from 'node:fs/promises';
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { transformSync } from 'esbuild';
const source = await readFile(new URL('../src/transfer-kind.ts', import.meta.url), 'utf8');
const js = transformSync(source, { loader: 'ts', target: 'es2022', format: 'esm' }).code;
const { uploadKind } = await import(`data:text/javascript;base64,${Buffer.from(js).toString('base64')}`);
test('shelf backups are explicitly routed to shelf restoration and zip books remain originals', () => {
  assert.equal(uploadKind('书架备份.zip', 'SHELF'), 'SHELF');
  assert.equal(uploadKind('book.zip', 'ORIGINAL'), 'ORIGINAL');
  assert.equal(uploadKind('shelf.zip', 'ORIGINAL'), 'ORIGINAL');
  assert.equal(uploadKind('backup.LGRB', 'READING_DATA'), 'READING_DATA');
  assert.equal(uploadKind('backup.lgrb', 'ORIGINAL'), 'BOOK');
  assert.equal(uploadKind('sources.lgsb', 'ORIGINAL'), 'SOURCES');
});
