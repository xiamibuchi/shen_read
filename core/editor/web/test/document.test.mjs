import test from 'node:test';
import assert from 'node:assert/strict';
import {DocumentTransfer, CHUNK_SIZE, MAX_LENGTH, completionOptions} from '../src/document.js';
import {detectLanguage, languageExtension} from '../src/languages.js';

test('5 MiB document including split emoji survives chunked transport', () => {
  const text = 'a'.repeat(CHUNK_SIZE - 1) + '😀中文' + 'x'.repeat(5 * 1024 * 1024);
  const transfer = new DocumentTransfer();
  for (let index = 0; index * CHUNK_SIZE < text.length; index++) {
    transfer.append(index, text.slice(index * CHUNK_SIZE, (index + 1) * CHUNK_SIZE));
  }
  assert.equal(transfer.finish(text.length), text);
});
test('missing, out-of-order, oversized and truncated chunks are rejected', () => {
  const transfer = new DocumentTransfer();
  assert.throws(() => transfer.append(1, 'x'));
  assert.throws(() => transfer.append(0, 'x'.repeat(CHUNK_SIZE + 1)));
  transfer.append(0, 'valid');
  assert.throws(() => transfer.finish(6));
  assert.throws(() => transfer.append(0, 'duplicate'));
  assert.equal(transfer.finish(5), 'valid');
});
test('document size bound is enforced before joining', () => {
  const transfer = new DocumentTransfer();
  for (let i = 0; i < MAX_LENGTH / CHUNK_SIZE; i++) transfer.append(i, 'a'.repeat(CHUNK_SIZE));
  assert.throws(() => transfer.append(MAX_LENGTH / CHUNK_SIZE, 'a'));
});
test('empty snapshots and resets preserve exact content', () => {
  const transfer = new DocumentTransfer();
  assert.equal(transfer.finish(0), ''); transfer.append(0, 'old'); transfer.reset();
  transfer.append(0, '\r\n\t中文'); assert.equal(transfer.finish(5), '\r\n\t中文');
});
test('language detection is bounded and explicit modes win', () => {
  assert.equal(detectLanguage('auto', '  {"中文":true}'), 'json');
  assert.equal(detectLanguage('auto', '<?xml version="1.0"?><feed/>'), 'xml');
  assert.equal(detectLanguage('auto', '<html><script>1</script></html>'), 'html');
  assert.equal(detectLanguage('auto', '<ul><li>中文</li></ul>'), 'html');
  assert.equal(detectLanguage('auto', '@js:result'), 'rule');
  assert.equal(detectLanguage('javascript', '{}'), 'javascript');
  assert.equal(detectLanguage('auto', 'a'.repeat(300) + '{}'), 'text');
});
test('all declared language modes can be constructed', () => {
  for (const language of ['text', 'json', 'javascript', 'html', 'css', 'xml', 'rule', 'regex']) {
    assert.ok(languageExtension(language));
  }
});
test('completion labels are data, including JS-looking and non-ASCII strings', () => {
  assert.deepEqual(completionOptions([{label:'中文',detail:'说明',apply:'"中文": '},{}]),
    [{label:'中文',type:'property',detail:'说明',apply:'"中文": '}]);
});
