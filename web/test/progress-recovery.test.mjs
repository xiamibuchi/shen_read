import { readFile } from 'node:fs/promises';
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { transformSync } from 'esbuild';

const source = await readFile(new URL('../src/progress-recovery.ts', import.meta.url), 'utf8');
const javascript = transformSync(source, { loader: 'ts', format: 'esm' }).code;
const { createProgressWake, shouldPollProgress } = await import(`data:text/javascript;base64,${Buffer.from(javascript).toString('base64')}`);

test('notification bursts during a request cause one follow-up snapshot', async () => {
  let release;
  const first = new Promise(resolve => { release = resolve; });
  let calls = 0;
  const wake = createProgressWake(() => true, async () => { if (++calls === 1) await first; });
  const running = wake();
  await wake();
  await wake();
  assert.equal(calls, 1);
  release();
  await running;
  assert.equal(calls, 2);
});

test('reconnection or return to the tab can refresh even without a new notification', async () => {
  let visible = false;
  let calls = 0;
  const wake = createProgressWake(() => visible, async () => { calls++; });
  await wake();
  assert.equal(calls, 0);
  visible = true;
  await wake();
  assert.equal(calls, 1);
});

test('periodic progress reads only back up an unavailable event stream', () => {
  assert.equal(shouldPollProgress(true, true, true), false);
  assert.equal(shouldPollProgress(true, true, false), true);
  assert.equal(shouldPollProgress(false, true, false), false);
  assert.equal(shouldPollProgress(true, false, false), false);
});
