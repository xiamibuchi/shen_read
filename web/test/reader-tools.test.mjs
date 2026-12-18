import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
import { JSDOM } from 'jsdom';
import { build } from 'esbuild';
import React, { act } from 'react';

const bundle = await build({ entryPoints: ['src/Reader.tsx'], absWorkingDir: process.cwd(), bundle: true, write: false,
  platform: 'node', format: 'cjs', external: ['react', 'react/jsx-runtime'], plugins: [{ name: 'reader-fixtures', setup(build) {
    build.onResolve({ filter: /^\.\/api$/ }, () => ({ path: 'api', namespace: 'fixture' }));
    build.onResolve({ filter: /^\.\/useWebProgress$/ }, () => ({ path: 'progress', namespace: 'fixture' }));
    build.onResolve({ filter: /^\.\/EpubFrame$/ }, () => ({ path: 'epub', namespace: 'fixture' }));
    build.onLoad({ filter: /.*/, namespace: 'fixture' }, args => ({ loader: 'js', contents: args.path === 'progress'
      ? `export const progressEventId = e => e.id; export function useWebProgress(){return { enabled:true,ready:true,state:{status:'READY',choices:[],history:[]},record(){},queued:0,setEnabled(){},retry(){}}}`
      : args.path === 'epub' ? 'export function EpubFrame(){return null}'
      : 'export class ApiError extends Error {} export async function restoreSession() {} export async function api(){return {items:[], bookVersion:"v"}}; export const messageOf=e=>e.message;' }));
  } }] });
const module = { exports: {} }; new Function('require', 'module', 'exports', bundle.outputFiles[0].text)(createRequire(import.meta.url), module, module.exports);

test('reading tools preserve draft input, block reader shortcuts in the dialog, and close on chapter navigation', async () => {
  const dom = new JSDOM('<div id="root"></div>', { url: 'http://preview.local/', pretendToBeVisual: true });
  for (const key of ['window','document','localStorage','HTMLElement','Element','Node']) globalThis[key] = key === 'window' ? dom.window : dom.window[key];
  globalThis.requestAnimationFrame = dom.window.requestAnimationFrame.bind(dom.window); globalThis.cancelAnimationFrame = dom.window.cancelAnimationFrame.bind(dom.window);
  globalThis.IS_REACT_ACT_ENVIRONMENT = true;
  dom.window.HTMLDialogElement.prototype.showModal = function () { this.open = true; };
  dom.window.HTMLDialogElement.prototype.close = function () { this.open = false; this.dispatchEvent(new dom.window.Event('close')); };
  let screens = 0; dom.window.scrollBy = () => screens++; dom.window.scrollTo = () => {};
  Object.defineProperty(document.documentElement, 'scrollHeight', { configurable: true, value: 2000 });
  const navigations = []; const chapter = { book: {id:'one',name:'示例书'}, chapters:[{index:0,title:'第一章'},{index:1,title:'第二章'}], index:0, text:'段落一\n段落二', revision:'v', windowStart:0, chapterLength:7, resumeOffset:0, format:'txt' };
  const { createRoot } = await import('react-dom/client');
  const root = createRoot(document.getElementById('root'));
  await act(async () => root.render(React.createElement(module.exports.Reader, {chapter,online:true,busy:false,onOpen:(...args)=>navigations.push(args),onBack(){},onUpdate(){}})));
  const tool = name => [...document.querySelectorAll('.reader-tools button')].find(e => e.textContent === name);
  await act(async () => tool('搜索').click());
  assert.equal(document.querySelector('dialog').open, true);
  const input = document.querySelector('.reader-search input');
  await act(async () => { Object.getOwnPropertyDescriptor(dom.window.HTMLInputElement.prototype, 'value').set.call(input, '关键字'); input.dispatchEvent(new dom.window.Event('input',{bubbles:true})); });
  await act(async () => document.dispatchEvent(new dom.window.KeyboardEvent('keydown',{key:'PageDown',bubbles:true})));
  assert.equal(screens,0);
  await act(async () => document.querySelector('[aria-label="关闭阅读工具"]').click());
  await act(async () => tool('搜索').click()); assert.equal(document.querySelector('.reader-search input'),input); assert.equal(input.value,'关键字');
  await act(async () => document.querySelector('[aria-label="关闭阅读工具"]').click());
  await act(async () => document.dispatchEvent(new dom.window.KeyboardEvent('keydown',{key:'PageDown',bubbles:true})));
  assert.equal(screens,1);
  await act(async () => tool('目录').click());
  await act(async () => [...document.querySelectorAll('.reader-toc button')].find(e=>e.textContent==='第二章').click());
  assert.equal(document.querySelector('dialog').open,false); assert.equal(navigations[0][1],1);
  await act(async () => tool('阅读外观').click());
  const theme=[...document.querySelectorAll('.reader-preferences select')].find(e=>[...e.options].some(o=>o.value==='dark'));
  await act(async () => { theme.value='dark';theme.dispatchEvent(new dom.window.Event('change',{bubbles:true})); });
  assert.equal(document.documentElement.dataset.theme,'dark');
  assert.equal(JSON.parse(localStorage.getItem('shenread-web-reading')).theme,'dark');
  assert.equal(localStorage.getItem('shenread-web-theme'),'dark');
  await act(async () => root.unmount()); assert.equal(document.documentElement.dataset.theme,'dark'); dom.window.close();
});
