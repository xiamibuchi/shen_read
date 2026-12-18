import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
import { JSDOM } from 'jsdom';
import { build } from 'esbuild';
import React, { act } from 'react';
import { createRoot } from 'react-dom/client';

const bundle = await build({ stdin: { contents: `export { LoadingBar } from './src/LoadingBar'; export { beginRequest } from './src/request-progress'; export { manualHandoffRequest } from './src/reading-handoff';`, resolveDir: process.cwd(), loader: 'tsx' },
  bundle: true, write: false, platform: 'node', format: 'cjs', external: ['react', 'react/jsx-runtime'] });
const module = { exports: {} }; new Function('require', 'module', 'exports', bundle.outputFiles[0].text)(createRequire(import.meta.url), module, module.exports);
const { LoadingBar, beginRequest, manualHandoffRequest } = module.exports;
const wait = ms => new Promise(resolve => setTimeout(resolve, ms));

test('progress line stays visible until all overlapping requests finish', async () => {
  const dom = new JSDOM('<div id="root"></div>'); globalThis.window = dom.window; globalThis.document = dom.window.document; globalThis.IS_REACT_ACT_ENVIRONMENT = true;
  const root = createRoot(document.getElementById('root'));
  await act(async () => root.render(React.createElement(LoadingBar)));
  const line = document.querySelector('[role=progressbar]');
  const first = beginRequest(); const second = beginRequest();
  await act(async () => wait(190)); assert.equal(line.classList.contains('active'), true);
  await act(async () => { first(); first(); await wait(20); }); assert.equal(line.classList.contains('active'), true);
  await act(async () => { second(); await wait(280); }); assert.equal(line.classList.contains('active'), false);
  await act(async () => { const fast = beginRequest(); fast(); await wait(180); }); assert.equal(line.classList.contains('active'), false);
  await act(async () => root.unmount()); dom.window.close();
});

test('manual handoff keeps the current position and optional base position together', () => {
  const position = { chapter: 3, offset: 42, revision: 'rev-1' };
  assert.deepEqual(manualHandoffRequest('book-1', position), {
    id: 'book-1', position: { ...position, basePosition: null },
  });
  const base = { chapter: 2, offset: 10, revision: 'rev-1' };
  assert.deepEqual(manualHandoffRequest('book-1', position, base), {
    id: 'book-1', position: { ...position, basePosition: base },
  });
});
