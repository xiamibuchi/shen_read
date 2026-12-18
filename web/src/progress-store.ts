import type { Locator } from './types';

export type ProgressPosition = { chapter: number; offset: number; revision: string };
export type ProgressUpdate = ProgressPosition & { sessionId: string; requestId: string; sequence: number };
export type ProgressChoice = { sessionId: string; requestId: string; sequence: number; eventId: string; expectedHeads: string[]; expectedPosition: Locator | null };
export type ProgressOperation = { kind: 'submit'; body: ProgressUpdate } | { kind: 'choose'; body: ProgressChoice };
export type ProgressQueue = { key: string; scope: string; bookId: string; sessionId: string; sequence: number; opened?: boolean; pending?: ProgressOperation; latest?: ProgressPosition; lease?: { holder: string; until: number } };
export function progressUuid() {
  const bytes = crypto.getRandomValues(new Uint8Array(16)); bytes[6] = bytes[6] & 15 | 64; bytes[8] = bytes[8] & 63 | 128;
  const value = [...bytes].map(byte => byte.toString(16).padStart(2, '0')).join('');
  return `${value.slice(0, 8)}-${value.slice(8, 12)}-${value.slice(12, 16)}-${value.slice(16, 20)}-${value.slice(20)}`;
}
let database: Promise<IDBDatabase> | undefined;
function db() {
  if (typeof indexedDB === 'undefined') return Promise.reject(new Error('浏览器不支持持久阅读队列，请切换手动接续。'));
  if (!database) database = new Promise<IDBDatabase>((resolve, reject) => {
    const request = indexedDB.open('shenread-progress-v1', 1);
    request.onupgradeneeded = () => request.result.createObjectStore('queue', { keyPath: 'key' });
    request.onsuccess = () => { request.result.onversionchange = () => { request.result.close(); database = undefined; }; resolve(request.result); };
    request.onerror = () => { database = undefined; reject(new Error('浏览器无法保存待同步位置，请允许此网站存储数据，或切换手动接续。')); };
    request.onblocked = () => reject(new Error('阅读队列正在更新，请关闭此网站的旧标签页后重试。'));
  });
  return database.catch(() => { database = undefined; throw new Error('浏览器无法保存待同步位置，请允许网站存储，或切换手动接续。'); });
}
async function change<T>(key: string, action: (record: ProgressQueue | undefined) => { value: T; record?: ProgressQueue }) {
  const opened = await db();
  return new Promise<T>((resolve, reject) => {
    const transaction = opened.transaction('queue', 'readwrite'); const store = transaction.objectStore('queue'); let value: T;
    const read = store.get(key);
    read.onsuccess = () => {
      try { const result = action(read.result); value = result.value; if (result.record) store.put(result.record); }
      catch (failure) { transaction.abort(); reject(failure); }
    };
    transaction.oncomplete = () => resolve(value);
    transaction.onerror = () => reject(new Error('阅读位置未能写入浏览器队列，请检查网站存储空间。'));
    transaction.onabort = () => reject(new Error('阅读队列写入已中断，当前位置仍保留在页面中。'));
  });
}
export function queueKey(scope: string, bookId: string, sessionId: string) { return JSON.stringify([scope, bookId, sessionId]); }
export async function ensureQueue(scope: string, bookId: string, sessionId: string) {
  const key = queueKey(scope, bookId, sessionId);
  return change(key, record => { const next = record || { key, scope, bookId, sessionId, sequence: 0 }; return { value: next, record: next }; });
}
export async function queuedFor(scope: string, bookId: string) {
  const opened = await db();
  return new Promise<ProgressQueue[]>((resolve, reject) => {
    const transaction = opened.transaction('queue', 'readonly'); const request = transaction.objectStore('queue').getAll();
    request.onsuccess = () => resolve((request.result as ProgressQueue[]).filter(record => record.scope === scope && record.bookId === bookId && (record.pending || record.latest)));
    request.onerror = () => reject(new Error('无法读取浏览器待同步位置。'));
  });
}
export async function checkpoint(key: string, sequence: number) {
  return change(key, record => { if (!record) throw new Error('本地阅读会话已丢失，请重新打开图书。'); const next = { ...record, opened: true, sequence: Math.max(record.sequence, sequence) }; return { value: next, record: next }; });
}
export async function enqueuePosition(key: string, position: ProgressPosition) {
  return change(key, record => {
    if (!record) throw new Error('阅读会话尚未建立，当前位置仍保留在页面中。');
    const next = { ...record, latest: position }; return { value: next, record: next };
  });
}
export async function enqueueChoice(key: string, choice: Omit<ProgressChoice, 'sequence' | 'requestId' | 'sessionId'>) {
  return change(key, record => {
    if (!record || record.pending || record.latest) throw new Error('仍有未确认的阅读动作，请先同步后重新选择。');
    const pending: ProgressOperation = { kind: 'choose', body: { ...choice, sessionId: record.sessionId, sequence: record.sequence + 1, requestId: progressUuid() } };
    const next = { ...record, pending }; return { value: next, record: next };
  });
}
export async function claimQueue(key: string, holder: string) {
  return change<ProgressQueue | undefined>(key, record => {
    if (!record || record.lease && record.lease.holder !== holder && record.lease.until > Date.now()) return { value: undefined };
    const next = { ...record };
    if (!next.pending && next.latest) {
      next.pending = { kind: 'submit', body: { ...next.latest, sessionId: next.sessionId, sequence: next.sequence + 1, requestId: progressUuid() } };
      next.latest = undefined;
    }
    if (!next.pending) return { value: undefined, record: { ...next, lease: undefined } };
    next.lease = { holder, until: Date.now() + 45_000 };
    return { value: next, record: next };
  });
}
export async function acknowledge(key: string, holder: string, requestId: string, sequence: number) {
  return change(key, record => {
    if (!record) return { value: undefined };
    const next = { ...record, sequence: Math.max(record.sequence, sequence) };
    if (next.pending?.body.requestId === requestId) next.pending = undefined;
    if (next.lease?.holder === holder) next.lease = undefined;
    return { value: next, record: next };
  });
}
export async function releaseQueue(key: string, holder: string) {
  return change(key, record => { if (!record) return { value: undefined }; const next = { ...record }; if (next.lease?.holder === holder) next.lease = undefined; return { value: next, record: next }; });
}

// A duplicated tab initially copies sessionStorage. Probe living documents before reusing its ID.
let tabPromise: Promise<string> | undefined;
let replaceTab: ((id: string) => void) | undefined;
export function renewProgressTab() {
  const id = progressUuid(); replaceTab?.(id);
  try { sessionStorage.setItem('shenread-progress-tab', id); } catch { /* The original pending records remain in IndexedDB. */ }
  tabPromise = Promise.resolve(id);
}
export function progressTab() {
  if (!tabPromise) tabPromise = new Promise<string>(resolve => {
    let tab: string; try { tab = sessionStorage.getItem('shenread-progress-tab') || progressUuid(); } catch { tab = progressUuid(); }
    replaceTab = id => { tab = id; };
    const instance = progressUuid(); let established = false;
    if (typeof BroadcastChannel === 'undefined') { resolve(progressUuid()); return; }
    const channel = new BroadcastChannel('shenread-progress-tabs');
    channel.onmessage = event => {
      const data = event.data;
      if (data?.tab !== tab || data.instance === instance) return;
      if (data.type === 'probe') channel.postMessage({ type: 'present', tab, instance, established, target: data.instance });
      if (data.type === 'present' && data.target === instance && (data.established || instance > data.instance)) {
        tab = progressUuid(); try { sessionStorage.setItem('shenread-progress-tab', tab); } catch { /* The durable queue still retains this session. */ }
      }
    };
    channel.postMessage({ type: 'probe', tab, instance });
    setTimeout(() => { established = true; try { sessionStorage.setItem('shenread-progress-tab', tab); } catch { /* Optional reload shortcut. */ } resolve(tab); }, 150);
    window.addEventListener('pagehide', event => { if (!event.persisted) channel.close(); });
  });
  return tabPromise;
}
