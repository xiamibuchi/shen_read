import 'fake-indexeddb/auto';
import { readFile } from 'node:fs/promises';
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { transformSync } from 'esbuild';

// The queue is browser-native TypeScript with no runtime imports. Transpile in memory so tests
// use the same implementation on every supported Vite Node version without a test bundler.
const source = await readFile(new URL('../src/progress-store.ts', import.meta.url), 'utf8');
const javascript = transformSync(source, { loader: 'ts', target: 'es2022', format: 'esm' }).code;
const store = await import(`data:text/javascript;base64,${Buffer.from(javascript).toString('base64')}`);
const position = offset => ({ chapter: 0, offset, revision: 'original-content' });
async function own(label) {
  const record = await store.ensureQueue(`phone-A:owner-A:${label}`, 'book', store.progressUuid());
  await store.checkpoint(record.key, 0); return record;
}

test('two tab workers can claim an immutable operation only once', async () => {
  const record = await own('claim'); await store.enqueuePosition(record.key, position(10));
  const claims = await Promise.all([store.claimQueue(record.key, 'tab-one'), store.claimQueue(record.key, 'tab-two')]);
  assert.equal(claims.filter(Boolean).length, 1);
  assert.equal(claims.find(Boolean).pending.body.offset, 10);
});

test('network retry retains request id, sequence and payload while new movement stays separate', async () => {
  const record = await own('retry'); await store.enqueuePosition(record.key, position(10));
  const first = await store.claimQueue(record.key, 'tab-one');
  await store.enqueuePosition(record.key, position(20)); await store.enqueuePosition(record.key, position(30));
  await store.releaseQueue(record.key, 'tab-one');
  const retry = await store.claimQueue(record.key, 'recovery-worker');
  assert.deepEqual(retry.pending, first.pending);
  assert.equal(retry.latest.offset, 30);
  await store.acknowledge(record.key, 'recovery-worker', first.pending.body.requestId, 1);
  const next = await store.claimQueue(record.key, 'tab-one');
  assert.equal(next.pending.body.offset, 30); assert.equal(next.pending.body.sequence, 2);
  assert.notEqual(next.pending.body.requestId, first.pending.body.requestId);
});

test('old receipts cannot clear a newer operation or lower the acknowledged sequence', async () => {
  const record = await own('stale'); await store.enqueuePosition(record.key, position(1));
  const first = await store.claimQueue(record.key, 'worker');
  await store.acknowledge(record.key, 'worker', first.pending.body.requestId, 1);
  await store.enqueuePosition(record.key, position(2));
  const second = await store.claimQueue(record.key, 'worker');
  await store.acknowledge(record.key, 'old-worker', first.pending.body.requestId, 0);
  await store.releaseQueue(record.key, 'worker');
  const preserved = await store.claimQueue(record.key, 'recovery');
  assert.deepEqual(preserved.pending, second.pending); assert.equal(preserved.sequence, 1);
});

test('host, pairing owner and book identities isolate recovery queues', async () => {
  const record = await own('isolation'); await store.enqueuePosition(record.key, position(5));
  assert.equal((await store.queuedFor(record.scope, record.bookId)).length, 1);
  assert.deepEqual(await store.queuedFor('phone-B:owner-A:isolation', record.bookId), []);
  assert.deepEqual(await store.queuedFor('phone-A:owner-B:isolation', record.bookId), []);
  assert.deepEqual(await store.queuedFor(record.scope, 'another-book'), []);
});

test('a server checkpoint never mutates the request waiting for its original receipt', async () => {
  const record = await own('checkpoint'); await store.enqueuePosition(record.key, position(7));
  const first = await store.claimQueue(record.key, 'worker'); await store.releaseQueue(record.key, 'worker');
  await store.checkpoint(record.key, 4);
  const retry = await store.claimQueue(record.key, 'recovery');
  assert.deepEqual(retry.pending, first.pending);
  await store.acknowledge(record.key, 'recovery', first.pending.body.requestId, 1);
  await store.enqueuePosition(record.key, position(8));
  assert.equal((await store.claimQueue(record.key, 'worker')).pending.body.sequence, 5);
});

test('a conflict choice cannot pass unsaved movement and is itself retried unchanged', async () => {
  const record = await own('choice');
  const choice = { eventId: 'phone:1', expectedHeads: ['phone:1'], expectedPosition: null };
  await store.enqueuePosition(record.key, position(10));
  await assert.rejects(store.enqueueChoice(record.key, choice));
  const movement = await store.claimQueue(record.key, 'worker');
  await assert.rejects(store.enqueueChoice(record.key, choice));
  await store.acknowledge(record.key, 'worker', movement.pending.body.requestId, 1);
  await store.enqueueChoice(record.key, choice);
  const first = await store.claimQueue(record.key, 'worker');
  assert.equal(first.pending.kind, 'choose'); assert.equal(first.pending.body.sequence, 2);
  await store.releaseQueue(record.key, 'worker');
  assert.deepEqual((await store.claimQueue(record.key, 'recovery')).pending, first.pending);
});

test('checking an empty queue does not lock out a recovery worker for a future action', async () => {
  const record = await own('empty'); assert.equal(await store.claimQueue(record.key, 'old-worker'), undefined);
  await store.enqueuePosition(record.key, position(1));
  assert.ok(await store.claimQueue(record.key, 'new-worker'));
});
