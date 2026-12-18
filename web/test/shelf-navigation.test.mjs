import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
import { JSDOM } from 'jsdom';
import { build } from 'esbuild';
import React, { act } from 'react';
import { createRoot } from 'react-dom/client';

const mocks = {
  api: `
    export class ApiError extends Error {
      constructor(message, status, code) {
        super(message);
        this.status = status;
        this.code = code;
      }
    }
    export async function api(path) {
      if (path.startsWith('library/read')) return { book: { id: '1', name: '测试书' }, index: 0 };
      throw new Error(path);
    }
    export async function authorizedFetch(path) { throw new Error('Unexpected request: ' + path); }
    export async function responseError() { return undefined; }
    export const messageOf = error => error.message;
  `,
  hooks: `export const useSession = () => ({ status:'online', session:{hostId:'phone',id:'browser',host:'手机'} });`,
  useEvents: `export const useEvents = () => ({ versions:{ books:0, sources:0 }, connected:true });`,
  Bookshelf: `import React, {useEffect, useState} from 'react'; export function Bookshelf({onRead}) { const [value,setValue]=useState('原始筛选'); useEffect(()=>{globalThis.shelfMounts++; return ()=>{globalThis.shelfUnmounts++}},[]); return <section><input aria-label="筛选" value={value} onChange={e=>setValue(e.target.value)}/><button onClick={()=>onRead({id:'1',name:'测试书'})}>打开图书</button><img alt="封面" src="blob:cover"/></section> }`,
  Reader: `import React from 'react'; export function Reader({onBack}) { return <button onClick={onBack}>返回书架</button> }`,
  Sources: `import React from 'react'; export function Sources(){ return <p>书源内容</p> }`,
  Pairing: `export function Pairing(){return null}`,
  Transfers: `export function Transfers(){return null}`,
  Devices: `export function Devices(){return null}`,
  Catalog: `export function Catalog(){return null}`,
  Icon: `export function Icon(){return null}`,
};
const bundle = await build({ entryPoints:['src/App.tsx'], absWorkingDir:process.cwd(), bundle:true, write:false, platform:'node', format:'cjs', external:['react','react/jsx-runtime'], plugins:[{name:'mock',setup(build) {
  build.onResolve({filter:/^\.\//}, args => { const key=args.path.slice(2); return key in mocks ? {path:key,namespace:'mock'} : undefined; });
  build.onLoad({filter:/.*/,namespace:'mock'}, args => ({contents:mocks[args.path],loader:'tsx'}));
}}] });
const module={exports:{}}; new Function('require','module','exports',bundle.outputFiles[0].text)(createRequire(import.meta.url),module,module.exports);

test('switching tabs and returning from a book preserves the shelf DOM and loaded cover', async () => {
  const dom=new JSDOM('<div id="root"></div>',{url:'http://phone.local/'}); globalThis.window=dom.window;globalThis.document=dom.window.document;globalThis.IS_REACT_ACT_ENVIRONMENT=true;globalThis.shelfMounts=0;globalThis.shelfUnmounts=0;
  globalThis.localStorage=dom.window.localStorage;
  localStorage.setItem('shenread-web-reading',JSON.stringify({theme:'dark'}));
  const root=createRoot(document.getElementById('root')); const button=name=>[...document.querySelectorAll('button')].find(x=>x.textContent===name);
  await act(async()=>root.render(React.createElement(module.exports.App)));
  assert.equal(document.documentElement.dataset.theme,'dark');
  const theme=document.querySelector('[aria-label="页面主题"]');
  await act(async()=>{theme.value='light';theme.dispatchEvent(new dom.window.Event('change',{bubbles:true}));});
  assert.equal(document.documentElement.dataset.theme,'light');
  assert.equal(localStorage.getItem('shenread-web-theme'),'light');
  const cover=document.querySelector('img[alt="封面"]'); const input=document.querySelector('input');
  await act(async()=>button('书源').click()); assert.equal(cover.isConnected,true); assert.equal(cover.closest('[hidden]') !== null,true);
  await act(async()=>button('书架').click()); assert.equal(document.querySelector('img[alt="封面"]'),cover); assert.equal(document.querySelector('input'),input);
  await act(async()=>button('打开图书').click()); assert.equal(cover.isConnected,true);
  await act(async()=>button('返回书架').click()); assert.equal(document.querySelector('img[alt="封面"]'),cover);
  assert.equal(document.documentElement.dataset.theme,'light');
  assert.equal(globalThis.shelfMounts,1);assert.equal(globalThis.shelfUnmounts,0);
  await act(async()=>root.unmount()); dom.window.close();
});
