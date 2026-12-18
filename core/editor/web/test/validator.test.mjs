import test from 'node:test';
import assert from 'node:assert/strict';

let output;
globalThis.self = {postMessage: message => {output = message;}};
await import('../src/validator.js');

test('JSON validation retains revision and reports errors without executing scripts', () => {
  self.onmessage({data:{revision:7,text:'{"中文":1}'}});
  assert.deepEqual(output.diagnostics, []);
  assert.equal(output.revision,7);
  self.onmessage({data:{revision:8,text:'{"中文":!}'}});
  assert.equal(output.diagnostics.length,1);
  assert.equal(output.diagnostics[0].severity,'error');
  assert.equal(output.revision,8);
});
test('formatting preserves unknown keys, script strings, CRLF and emoji values', () => {
  const document = {unknown:{script:'<script>alert("中文😀")</script>\r\n',n:42}};
  self.onmessage({data:{kind:'format',revision:2,text:JSON.stringify(document)}});
  assert.deepEqual(JSON.parse(output.formatted),document);
  assert.equal(output.kind,'format');
  assert.equal(output.diagnostics.length,0);
});
test('5 MiB single-line JSON validates in the worker boundary', () => {
  const text = JSON.stringify({value:'中'.repeat(5*1024*1024)});
  self.onmessage({data:{revision:3,text}});
  assert.deepEqual(output.diagnostics,[]);
});
test('formatting preserves large integer literals and duplicate keys exactly', () => {
  self.onmessage({data:{kind:'format',revision:4,text:'{"n":9007199254740993,"n":9007199254740995}'}});
  assert.ok(output.formatted.includes('9007199254740993'));
  assert.ok(output.formatted.includes('9007199254740995'));
  assert.equal((output.formatted.match(/"n"/g) || []).length,2);
});
