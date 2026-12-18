import { PublicationDocument, type FrameDocument } from './document';
import type { ReadingPreferences } from '../reading-preferences';
type FramePreferences = ReadingPreferences & { colors?: { background: string; text: string; dark: boolean } };

const token = (document.currentScript as HTMLScriptElement).dataset.token!;
const pending = new Map<number, { resolve: (value: { bytes: ArrayBuffer; mediaType: string }) => void; reject: (reason: Error) => void; timer: ReturnType<typeof setTimeout> }>();
let requestId = 0; let initialized = false; let config: FrameDocument; let publication: PublicationDocument;
let main: HTMLElement; let interacted = false; let scrollTimer: ReturnType<typeof setTimeout>; let selectionTimer: ReturnType<typeof setTimeout>;
let lastViewportTop = 0; let lastViewportHeight = 600; let lastWidth = innerWidth; let sizeObserver: ResizeObserver | undefined; let sizeCount = 0; let sizeWindow = 0; let lastHeight = 0;
let readingStyle: HTMLStyleElement; let preferences: FramePreferences; let lastOffset = 0; let applying = false;
let noteDialog: HTMLDialogElement | undefined; let noteHref = ''; const noteHistory: string[] = [];
const send = (type: string, extra: Record<string, unknown> = {}) => parent.postMessage({ type, token, ...extra }, '*');
const read = (href: string) => new Promise<{ bytes: ArrayBuffer; mediaType: string }>((resolve, reject) => {
  const id = ++requestId; const timer = setTimeout(() => { pending.delete(id); reject(new Error('读取 EPUB 资源超时，请重新打开本章。')); }, 30_000);
  pending.set(id, { resolve, reject, timer }); send('shenread-resource', { id, href });
});
function caret(x: number, y: number) {
  const point = (document as Document & { caretPositionFromPoint?: (x: number, y: number) => { offsetNode: Node; offset: number } | null }).caretPositionFromPoint?.(x, y);
  if (point) return publication?.offsetAt(point.offsetNode, point.offset);
  const range = (document as Document & { caretRangeFromPoint?: (x: number, y: number) => Range | null }).caretRangeFromPoint?.(x, y);
  return range ? publication?.offsetAt(range.startContainer, range.startOffset) : undefined;
}
function emitOffset(offset: number) { lastOffset = offset; send('shenread-offset', { offset }); }
function emit(element: Element | null | undefined) {
  const span = publication?.span(element || null);
  if (span) emitOffset(span.start);
}
function applyPreferences(value: FramePreferences) {
  preferences = value;
  if (!readingStyle) return;
  applying = true; interacted = false;
  const font = value.font === 'publication' ? '' : `body,body *{font-family:${value.font === 'serif' ? 'serif' : 'sans-serif'}!important}`;
  const paged = value.mode === 'screen' ? `html{height:100%;overflow:hidden}body{box-sizing:border-box;width:100vw;height:100vh;column-width:calc(100vw - ${2 * value.margin}em);column-gap:${2 * value.margin}em;column-fill:auto;overflow:visible}` : 'html{height:auto!important;min-height:0!important;overflow:hidden!important}body{height:auto!important;min-height:0!important;column-width:auto;column-count:auto;overflow:hidden!important}';
  const colors = value.colors;
  const palette = colors ? `body{background-color:${colors.background}!important;color:${colors.text}!important}${colors.dark ? `body *{color:inherit!important;background-color:transparent!important}` : ''}` : 'body{background:Canvas;color:CanvasText}';
  readingStyle.textContent = `:root{color-scheme:${value.theme === 'system' ? 'light dark' : value.theme};font-size:${value.fontSize}px!important}body{margin:0!important;padding:${value.margin}em!important;line-height:${value.lineHeight}!important;overflow-wrap:anywhere}img{max-width:100%;height:auto}svg{max-width:100%}pre{overflow:auto}ruby{ruby-position:over}${font}${paged}${palette}`;
  requestAnimationFrame(() => { if (main) go(lastOffset); applying = false; });
}
function reportHeight() {
  if (!main || preferences.mode !== 'scroll') return;
  const height = Math.ceil(Math.max(document.body.getBoundingClientRect().height, document.body.scrollHeight));
  if (height === lastHeight) return;
  if (Date.now() - sizeWindow > 1000) { sizeWindow = Date.now(); sizeCount = 0; }
  if (++sizeCount > 20 || height > 10_000_000) { sizeObserver?.disconnect(); send('shenread-error', { message: '本章布局无法稳定展开，已切换为原文阅读。' }); return; }
  lastHeight = height; send('shenread-layout', { height });
}
function go(offset: number, fragment?: string) {
  interacted = false; lastOffset = offset;
  const target = fragment ? document.getElementById(decodeURIComponent(fragment.replace(/^#/, ''))) : undefined;
  const elements = [...main.querySelectorAll('[data-shenread-block]')];
  const element = target || elements.reverse().find(node => (publication.span(node)?.start ?? Infinity) <= offset);
  const point = target ? undefined : publication.domPoint(offset);
  let rect: DOMRect | undefined;
  if (point) { const range = document.createRange(); range.setStart(point.node, point.offset); range.collapse(true); rect = range.getBoundingClientRect(); }
  else rect = element?.getBoundingClientRect();
  if (preferences.mode === 'scroll') { reportHeight(); if (rect) send('shenread-scroll-to', { y: Math.max(0, rect.top - preferences.margin * preferences.fontSize) }); }
  else { if (rect) window.scrollTo(Math.floor((rect.left + scrollX) / innerWidth) * innerWidth, 0); window.scrollTo(Math.round(scrollX / innerWidth) * innerWidth, 0); }
}
function screen(direction: number) {
  if (preferences.mode === 'scroll') { send('shenread-outer-step', { direction }); return; }
  interacted = true;
  const horizontal = preferences.mode === 'screen';
  const position = horizontal ? Math.abs(scrollX) : scrollY;
  const viewport = horizontal ? innerWidth : innerHeight;
  const length = horizontal ? document.documentElement.scrollWidth : document.documentElement.scrollHeight;
  const atBoundary = direction > 0 ? position + viewport >= length - 2 : position <= 2;
  if (atBoundary) send('shenread-boundary', { direction });
  else if (horizontal) window.scrollBy(direction * innerWidth * (getComputedStyle(main).direction === 'rtl' ? -1 : 1), 0);
  else window.scrollBy(0, direction * Math.max(60, innerHeight - 40));
}
async function note(href: string, remember = true) {
  interacted = false; clearTimeout(scrollTimer);
  if (remember && noteHref) { noteHistory.push(noteHref); if (noteHistory.length > 8) noteHistory.shift(); }
  const split = href.indexOf('#'); const path = split < 0 ? href : href.slice(0, split); const fragment = split < 0 ? '' : href.slice(split + 1);
  const html = await publication.render(path, false);
  const parsed = new DOMParser().parseFromString(`<html><head>${html.head}</head><body>${html.body}</body></html>`, 'text/html');
  const target = fragment ? parsed.getElementById(decodeURIComponent(fragment)) : parsed.body;
  if (!target) throw new Error('这条书内注释已不存在');
  const dialog = noteDialog || document.createElement('dialog'); noteDialog = dialog; noteHref = href;
  dialog.setAttribute('aria-label', '书内注释'); dialog.style.cssText = 'max-width:90vw!important;max-height:75vh!important;overflow:auto!important;padding:1em!important;display:block!important';
  if (preferences.mode === 'scroll') dialog.style.cssText += `position:fixed!important;left:0!important;right:0!important;top:${lastViewportTop + lastViewportHeight / 2}px!important;bottom:auto!important;transform:translateY(-50%)!important;margin:0 auto!important;max-height:${lastViewportHeight * .75}px!important`;
  const dismiss = () => { dialog.close(); dialog.remove(); noteDialog = undefined; noteHref = ''; noteHistory.length = 0; send('shenread-note-state', { open: false }); };
  const wrapper = document.createElement('div'); const shadow = wrapper.attachShadow({ mode: 'closed' });
  const style = document.createElement('style'); style.textContent = ':host{font:18px/1.7 system-ui;color:CanvasText;background:Canvas}button{font:inherit;padding:.4em;margin:0 .5em 1em 0}img,svg{max-width:100%}';
  const close = document.createElement('button'); close.textContent = '关闭注释'; close.onclick = dismiss;
  const back = document.createElement('button'); back.textContent = '上一条注释'; back.disabled = !noteHistory.length; back.onclick = () => { const previous = noteHistory.pop(); if (previous) void note(previous, false); };
  const content = document.createElement('div'); content.append(document.importNode(target, true)); shadow.append(style, back, close, content);
  dialog.replaceChildren(wrapper);
  if (!dialog.isConnected) { document.body.append(dialog); dialog.addEventListener('cancel', dismiss, { once: true }); dialog.showModal(); }
  send('shenread-note-state', { open: true });
  send('shenread-selection', { selection: null, unavailable: false });
  shadow.addEventListener('click', event => {
    const link = (event.target as Element).closest('[data-shenread-link]'); if (!link) return;
    event.preventDefault(); event.stopPropagation(); const next = link.getAttribute('data-shenread-link');
    if (!next) return;
    if (next.split('#')[0] === config.href) {
      const id = decodeURIComponent(next.split('#')[1] || ''); const bodyTarget = document.getElementById(id);
      if (bodyTarget && bodyTarget.closest('[data-shenread-block]')) { dismiss(); go(0, '#' + id); return; }
    }
    void note(next).catch(error => send('shenread-error', { message: error.message }));
  });
}
async function init(message: { document: FrameDocument; preferences: FramePreferences; offset: number; fragment?: string }) {
  config = message.document; publication = new PublicationDocument(config, read);
  const html = await publication.render();
  readingStyle = document.createElement('style'); lastOffset = message.offset;
  const parsed = new DOMParser().parseFromString(`<html><head>${html.head}</head><body>${html.body}</body></html>`, 'text/html');
  // DOMPurify and CSS Tree have processed every author node and URL in the opaque origin.
  const styles: Promise<void>[] = [];
  for (const node of [...parsed.head.childNodes]) {
    const added = document.importNode(node, true);
    if (added instanceof HTMLLinkElement) styles.push(new Promise(resolve => { added.onload = () => resolve(); added.onerror = () => resolve(); }));
    document.head.append(added);
  }
  document.head.append(readingStyle);
  for (const [name, value] of html.htmlAttributes) if (['class', 'id', 'lang', 'dir'].includes(name)) document.documentElement.setAttribute(name, value);
  for (const [name, value] of html.bodyAttributes) document.body.setAttribute(name, value);
  document.body.replaceChildren(...[...parsed.body.childNodes].map(node => document.importNode(node, true)));
  main = document.body; applyPreferences(message.preferences);
  sizeObserver = new ResizeObserver(reportHeight); sizeObserver.observe(document.body);
  await Promise.race([Promise.all(styles), new Promise(resolve => setTimeout(resolve, 1500))]);
  await Promise.race([document.fonts.ready, new Promise(resolve => setTimeout(resolve, 1500))]);
  go(message.offset, message.fragment);
  if (message.fragment) emit(document.getElementById(decodeURIComponent(message.fragment.replace(/^#/, ''))));
  send('shenread-rendered');
}
window.addEventListener('message', event => {
  if (event.source !== parent || event.data?.token !== token) return;
  const data = event.data;
  if (data.type === 'shenread-init' && !initialized) { initialized = true; void init(data).catch(error => send('shenread-error', { message: error.message })); }
  if (data.type === 'shenread-resource-result') {
    const request = pending.get(data.id); if (!request) return; pending.delete(data.id); clearTimeout(request.timer);
    if (data.error) request.reject(new Error(data.error));
    else if (data.bytes instanceof ArrayBuffer && typeof data.mediaType === 'string') request.resolve({ bytes: data.bytes, mediaType: data.mediaType });
    else request.reject(new Error('EPUB 资源回执格式无效'));
  }
  if (data.type === 'shenread-go' && Number.isSafeInteger(data.offset) && main) go(data.offset, data.fragment);
  if (data.type === 'shenread-screen' && (data.direction === 1 || data.direction === -1) && main) screen(data.direction);
  if (data.type === 'shenread-preferences' && main) { lastHeight = 0; applyPreferences(data.preferences); }
  if (data.type === 'shenread-viewport' && main && preferences.mode === 'scroll' && Number.isFinite(data.top) && Number.isFinite(data.height)) {
    lastViewportTop = Math.max(0, data.top); lastViewportHeight = Math.max(1, data.height);
    if (data.user && !applying && !noteDialog) {
      const margin = preferences.margin * preferences.fontSize; const point = caret(Math.min(innerWidth - 8, margin + 8), Math.min(innerHeight - 8, lastViewportTop + margin + 8));
      if (point) emitOffset(point.offset); else emit([...main.querySelectorAll('[data-shenread-block]')].find(node => node.getBoundingClientRect().bottom > lastViewportTop + 8));
    }
  }
});
document.addEventListener('click', event => {
  if (!main || (event.target as Element).closest('dialog')) return;
  const link = (event.target as Element).closest('[data-shenread-link]');
  if (link) {
    event.preventDefault(); const href = link.getAttribute('data-shenread-link')!;
    const noteLike = (link.getAttribute('epub:type') || '').split(/\s/u).includes('noteref') || link.getAttribute('role') === 'doc-noteref';
    const path = href.split('#')[0];
    if (noteLike || !config.manifest.readingOrder.some(item => item.href === path)) void note(href).catch(error => send('shenread-error', { message: error.message }));
    else if (path === config.href) { go(0, href.slice(path.length)); interacted = true; emit(document.getElementById(decodeURIComponent(href.slice(path.length + 1)))); }
    else send('shenread-link', { href });
    return;
  }
  interacted = true; const point = caret((event as MouseEvent).clientX, (event as MouseEvent).clientY);
  if (point) emitOffset(point.offset); else emit(event.target as Element);
});
let lastWheel = 0;
document.addEventListener('wheel', event => {
  if ((event.target as Element).closest('dialog')) return;
  interacted = true;
  if (preferences?.mode === 'scroll' && Math.abs(event.deltaY) > 0) { event.preventDefault(); send('shenread-outer-wheel', { delta: event.deltaY * (event.deltaMode === 1 ? preferences.fontSize : event.deltaMode === 2 ? 600 : 1) }); return; }
  if (preferences?.mode === 'screen' && Math.abs(event.deltaY) > Math.abs(event.deltaX)) {
    event.preventDefault(); if (Date.now() - lastWheel > 200) { lastWheel = Date.now(); screen(event.deltaY > 0 ? 1 : -1); }
  }
}, { passive: false });
let touchY: number | undefined;
document.addEventListener('touchstart', event => { if (!(event.target as Element).closest('dialog')) { interacted = true; touchY = event.touches.length === 1 ? event.touches[0].clientY : undefined; } }, { passive: true });
document.addEventListener('touchmove', event => {
  if (preferences?.mode !== 'scroll' || touchY === undefined || event.touches.length !== 1 || (event.target as Element).closest('dialog') || !window.getSelection()?.isCollapsed) return;
  const next = event.touches[0].clientY; if (Math.abs(touchY - next) < 4) return;
  event.preventDefault(); send('shenread-outer-wheel', { delta: touchY - next }); touchY = next;
}, { passive: false });
document.addEventListener('scroll', () => {
  if (!interacted || !main || applying || preferences.mode === 'scroll') return;
  clearTimeout(scrollTimer); scrollTimer = setTimeout(() => {
    const margin = preferences.margin * preferences.fontSize;
    const point = caret(Math.min(innerWidth - 8, margin + 8), Math.min(innerHeight - 8, margin + 8));
    if (point) emitOffset(point.offset);
    else emit([...main.querySelectorAll('[data-shenread-block]')].find(node => { const rect = node.getBoundingClientRect(); return rect.bottom > 8 && rect.right > 8 && rect.left < innerWidth; }));
  }, 150);
}, { passive: true });
document.addEventListener('selectionchange', () => {
  if (noteDialog) return;
  clearTimeout(selectionTimer); selectionTimer = setTimeout(() => {
    const selection = publication?.selection(window.getSelection());
    send('shenread-selection', { selection: selection || null, unavailable: !window.getSelection()?.isCollapsed && !selection });
  }, 120);
});
document.addEventListener('keydown', event => {
  if (event.altKey || event.ctrlKey || event.metaKey || event.defaultPrevented || (event.target as Element).closest('input,textarea,select,button,dialog,[contenteditable]')) return;
  if (![' ', 'PageDown', 'PageUp', 'ArrowLeft', 'ArrowRight'].includes(event.key)) return;
  event.preventDefault(); screen(['PageUp', 'ArrowLeft'].includes(event.key) || event.key === ' ' && event.shiftKey ? -1 : 1);
});
window.addEventListener('pagehide', () => { sizeObserver?.disconnect(); publication?.close(); pending.forEach(request => { clearTimeout(request.timer); request.reject(new Error('章节已关闭')); }); pending.clear(); });
window.addEventListener('resize', () => { if (preferences && main && (innerWidth !== lastWidth || preferences.mode === 'screen')) { lastWidth = innerWidth; applyPreferences(preferences); } });
send('shenread-frame-ready');
