import assert from 'node:assert/strict';
import { test } from 'node:test';
import { shenread } from '../src/generated/lan.js';

test('event subscription and batch preserve cursor, filters, and reset', () => {
  const { EventSubscription, EventBatch } = shenread.lan.v1;
  const subscription = { cursor: 'epoch:42', topics: ['books', 'notes'], bookId: 'book-1' };
  assert.deepEqual(EventSubscription.toObject(EventSubscription.decode(EventSubscription.encode(subscription).finish())), subscription);
  const batch = { cursor: 'epoch:43', reset: true, changes: [{ topic: 'notes', bookIds: ['book-1'] }] };
  assert.deepEqual(EventBatch.toObject(EventBatch.decode(EventBatch.encode(batch).finish())), batch);
});

test('transfer manifest preserves a large byte count', () => {
  const { TransferManifest } = shenread.lan.v1;
  const message = TransferManifest.fromObject({ id: 't1', bytes: '4294967296', chunkHashes: ['hash'] });
  const decoded = TransferManifest.decode(TransferManifest.encode(message).finish());
  assert.equal(TransferManifest.toObject(decoded, { longs: String }).bytes, '4294967296');
});

test('fixed publications carry a count and revive the phone page identity without a synthetic table of contents', () => {
  const { ReadingChapter } = shenread.lan.v1;
  const chapter = { format: 'comic', pageCount: 240, index: 12, basePosition: { resource: 'page-v1', pageId: 'pages/013.jpg', chapterIndex: 12 } };
  const decoded = ReadingChapter.toObject(ReadingChapter.decode(ReadingChapter.encode(chapter).finish()));
  assert.deepEqual(decoded, chapter);
});
