import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
import { test } from 'node:test';
import { build } from 'esbuild';
import { JSDOM } from 'jsdom';
import React, { act } from 'react';

const fixtures = {
  api: 'export const api = async () => ({}); export const messageOf = String;',
  AuthorizedImage: 'import React from "react"; export const AuthorizedImage = props => React.createElement("img", {alt: props.alt, onLoad: props.onLoad, "data-path": props.path});',
  useWebProgress: 'export const useWebProgress = () => ({enabled: true, ready: true, state: globalThis.progressState, record: value => globalThis.recorded.push(value)}); export const progressEventId = event => event.id;',
};
const bundle = await build({
  entryPoints: ['src/FixedPageReader.tsx'], bundle: true, write: false, platform: 'node', format: 'cjs',
  external: ['react', 'react/jsx-runtime'], plugins: [{
    name: 'fixed-reader-fixtures', setup(builder) {
      builder.onResolve({ filter: /^\.\/(api|AuthorizedImage|useWebProgress)$/ }, args => ({
        path: args.path.slice(2), namespace: 'fixtures',
      }));
      builder.onLoad({ filter: /.*/, namespace: 'fixtures' }, args => ({ contents: fixtures[args.path] }));
    },
  }],
});
const module = { exports: {} };
new Function('require', 'module', 'exports', bundle.outputFiles[0].text)(createRequire(import.meta.url), module, module.exports);

test('comic uses the shared Web reader tools, preloads adjacent pages, and grows the strip without a manual break', async () => {
  const dom = new JSDOM('<div id="root"></div>', { url: 'http://preview.local/' });
  for (const key of ['window', 'document', 'localStorage', 'HTMLElement']) globalThis[key] = dom.window[key];
  globalThis.recorded = [];
  globalThis.IS_REACT_ACT_ENVIRONMENT = true;
  dom.window.HTMLDialogElement.prototype.showModal = function () { this.open = true; };
  dom.window.HTMLDialogElement.prototype.close = function () { this.open = false; };
  let sentinel;
  globalThis.IntersectionObserver = class {
    constructor(callback) { this.callback = callback; }
    observe(element) { sentinel = () => this.callback([{ target: element, isIntersecting: true }]); }
    disconnect() {}
  };
  const { createRoot } = await import('react-dom/client');
  const root = createRoot(document.getElementById('root'));
  const chapter = { book: { id: 'comic', name: '漫画' }, originScope: 'scope', format: 'comic', index: 4, pageCount: 50, revision: 'rev' };
  const props = { chapter, online: true, sameSession: true, onBack() {}, onContinue() {} };
  const image = () => document.querySelector('.fixed-sheet:not([hidden]) img');
  const load = async element => act(async () => (element ?? image()).dispatchEvent(new window.Event('load')));
  const tool = label => document.querySelector(`.reader-tools button[aria-label="${label}"]`);
  const select = async value => {
    await act(async () => tool('阅读外观').click());
    const mode = document.querySelector('dialog select');
    mode.value = value;
    await act(async () => mode.dispatchEvent(new window.Event('change', { bubbles: true })));
    await act(async () => document.querySelector('dialog [aria-label="关闭阅读工具"]').click());
  };
  try {
    await act(async () => root.render(React.createElement(module.exports.FixedPageReader, props)));
    assert.match(image().dataset.path, /id=comic&revision=rev&page=4$/);
    assert.equal(document.querySelector('input'), null);
    await act(async () => document.querySelector('.reader-footer button[aria-haspopup="dialog"]').click());
    assert.equal(document.querySelector('dialog input').value, '5');
    await act(async () => window.dispatchEvent(new window.KeyboardEvent('keydown', { key: 'ArrowRight' })));
    assert.match(image().dataset.path, /page=4$/);
    await act(async () => document.querySelector('dialog [aria-label="关闭阅读工具"]').click());
    await load();
    assert.deepEqual(recorded, []);
    globalThis.progressState = { status: 'AVAILABLE', history: [], choices: [{ id: 'phone-1', deviceName: '手机', locator: { chapterIndex: 20, pageId: 'image-20' } }] };
    await act(async () => root.render(React.createElement(module.exports.FixedPageReader, props)));
    assert.match(document.querySelector('.reader-progress-notice [role="status"]').textContent, /手机.*第 21 页/);
    assert.match(image().dataset.path, /page=4$/);
    await act(async () => document.querySelector('.reader-progress-notice button').click());
    assert.match(document.querySelector('dialog[open]').textContent, /从此位置继续/);
    assert.deepEqual(recorded, []);
    await act(async () => document.querySelector('dialog [aria-label="关闭阅读工具"]').click());
    globalThis.progressState = { ...globalThis.progressState, status: 'CONFLICT' };
    await act(async () => root.render(React.createElement(module.exports.FixedPageReader, props)));
    assert.match(document.querySelector('.reader-progress-notice [role="status"]').textContent, /有多个阅读位置/);
    assert.match(image().dataset.path, /page=4$/);
    delete globalThis.progressState;
    const adjacent = document.querySelector('[data-page="5"] img');
    await load(adjacent);
    await select('rtl');
    await act(async () => window.dispatchEvent(new window.KeyboardEvent('keydown', { key: 'ArrowLeft' })));
    assert.equal(image(), adjacent);
    assert.match(image().dataset.path, /page=5$/);
    assert.deepEqual(recorded, [{ chapter: 5, offset: 0, revision: 'rev' }]);
    await select('strip');
    assert.equal(document.querySelectorAll('.fixed-sheet').length, 12);
    const anchor = image();
    await act(async () => sentinel());
    assert.equal(document.querySelectorAll('.fixed-sheet').length, 24);
    assert.equal(image(), anchor);
    assert.equal([...document.querySelectorAll('button')].some(button => button.textContent === '下一段'), false);
    await act(async () => root.render(React.createElement(module.exports.FixedPageReader, { ...props, sameSession: false })));
    assert.equal(document.querySelectorAll('img').length, 0);
  } finally {
    await act(async () => root.unmount());
    delete globalThis.IntersectionObserver;
    delete globalThis.progressState;
    dom.window.close();
  }
});
