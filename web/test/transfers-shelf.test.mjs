import { test } from 'node:test';
import assert from 'node:assert/strict';
import { File } from 'node:buffer';
import { createRequire } from 'node:module';
import { JSDOM } from 'jsdom';
import { build } from 'esbuild';
import React, { act } from 'react';
import { createRoot } from 'react-dom/client';

const bundle = await build({ entryPoints: ['src/Transfers.tsx'], absWorkingDir: process.cwd(), bundle: true, write: false,
  platform: 'node', format: 'cjs', external: ['react', 'react/jsx-runtime'], plugins: [{ name: 'mock-api', setup(build) {
    build.onResolve({ filter: /^\.\/api$/ }, () => ({ path: 'api', namespace: 'mock' }));
    build.onResolve({ filter: /^\.\/hooks$/ }, () => ({ path: 'hooks', namespace: 'mock' }));
    build.onLoad({ filter: /.*/, namespace: 'mock' }, args => ({ contents: args.path === 'hooks'
      ? 'export const useVisibleTask = () => ({task: undefined, error: undefined});'
      : 'export const api = (...args) => globalThis.testTransferApi(...args); export const messageOf = e => e.message; export const textOf = JSON.stringify; export const authorizedFetch = (...args) => globalThis.testTransferFetch(...args); export const responseError = async () => undefined;', loader: 'js' }));
  } }] });
const module = { exports: {} }; new Function('require', 'module', 'exports', bundle.outputFiles[0].text)(createRequire(import.meta.url), module, module.exports);
const { Transfers } = module.exports;

test('web export and upload use shelf protocol and require preview before restore', async () => {
  const dom = new JSDOM('<div id="root"></div>', { url: 'http://phone.local/' });
  globalThis.window = dom.window; globalThis.document = dom.window.document; globalThis.localStorage = dom.window.localStorage;
  globalThis.IS_REACT_ACT_ENVIRONMENT = true;
  const calls = [];
  const task = { id: 'task1', kind: 'SHELF', direction: 'IMPORT', state: 'VERIFIED', title: '书架', fileName: 'shelf.zip', bytes: 5, receivedBytes: 5, missingChunks: [] };
  globalThis.testTransferApi = async (path, body) => {
    calls.push({ path, body });
    if (path === 'capabilities') return { limits: { chunkBytes: 1024, transferBytes: 10000, stagingBytes: 20000 } };
    if (path === 'transfers') return [];
    if (path === 'transfers/exports') return { ...task, direction: 'EXPORT', state: 'READY' };
    if (path === 'transfers/receive') return task;
    if (path.endsWith('/verify')) return task;
    if (path.endsWith('/preview')) return { ...task, state: 'PREVIEW', preview: { id: 'preview1', title: '书架备份', count: 3, decisions: ['RESTORE_SHELF'] } };
    if (path.endsWith('/commit')) return { ...task, state: 'COMPLETED' };
    throw Error(`Unexpected ${path}`);
  };
  const root = createRoot(document.getElementById('root'));
  const button = text => [...document.querySelectorAll('button')].find(item => item.textContent === text);
  await act(async () => root.render(React.createElement(Transfers, { online: true, onExportConsumed() {} })));
  const exportButtons = [...document.querySelectorAll('button')].map(item => item.textContent);
  assert.ok(exportButtons.indexOf('导出书源备份') < exportButtons.indexOf('导出全书架备份'));
  await act(async () => button('导出书源备份').click());
  await act(async () => button('生成备份').click());
  assert.equal(calls.find(call => call.path === 'transfers/exports').body.kind, 'SOURCES');
  calls.length = 0;
  await act(async () => button('导出全书架备份').click());
  await act(async () => button('生成备份').click());
  assert.equal(calls.find(call => call.path === 'transfers/exports').body.kind, 'SHELF');
  const select = document.querySelector('select');
  await act(async () => { select.value = 'SHELF'; select.dispatchEvent(new dom.window.Event('change', { bubbles: true })); });
  const input = document.querySelector('input[type=file]');
  Object.defineProperty(input, 'files', { configurable: true, value: [new File(['12345'], 'shelf.zip')] });
  await act(async () => { input.dispatchEvent(new dom.window.Event('change', { bubbles: true })); await new Promise(resolve => setTimeout(resolve, 20)); });
  assert.equal(calls.find(call => call.path === 'transfers/receive').body.manifest.kind, 'SHELF');
  assert.equal(calls.some(call => call.path.endsWith('/commit')), false);
  await act(async () => button('生成导入预览').click());
  assert.match(document.body.textContent, /备份包含 3 本图书/);
  assert.match(document.body.textContent, /恢复书架备份/);
  assert.equal(calls.some(call => call.path.endsWith('/commit')), false);
  await act(async () => button('确认导入').click());
  assert.equal(calls.find(call => call.path.endsWith('/commit')).body.decision, 'RESTORE_SHELF');
  await act(async () => root.unmount()); dom.window.close();
});
