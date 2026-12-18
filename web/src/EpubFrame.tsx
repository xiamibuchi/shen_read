import { useEffect, useImperativeHandle, useMemo, useRef, useState, type Ref } from 'react';
import { api, apiBytes, messageOf } from './api';
import type { Chapter, EpubManifest, EpubSelection } from './types';
import type { ReadingPreferences } from './reading-preferences';
import { readingViewport } from './reading-viewport';

export type EpubFrameHandle = { screen: (direction: number) => void; go: (offset: number) => void };
export function EpubFrame({ chapter, offset, preferences, onChoose, onSelection, onLink, onBoundary, onError, onRendered, fragment, ref }: {
  chapter: Chapter; offset: number; preferences: ReadingPreferences; onChoose: (offset: number) => void;
  onSelection: (selection?: EpubSelection, unavailable?: boolean) => void; onLink: (href: string) => void;
  onBoundary: (direction: number) => void; onError: (message: string) => void; onRendered: () => void; fragment?: string; ref?: Ref<EpubFrameHandle>;
}) {
  const frame = useRef<HTMLIFrameElement>(null);
  const [height, setHeight] = useState(600);
  const [noteOpen, setNoteOpen] = useState(false);
  const outerInteraction = useRef(false);
  const current = useRef({ offset, preferences, onChoose, onSelection, onLink, onBoundary, onError, onRendered }); current.current = { offset, preferences, onChoose, onSelection, onLink, onBoundary, onError, onRendered };
  function framePreferences() {
    const style = getComputedStyle(document.documentElement); const theme = current.current.preferences.theme;
    return { ...current.current.preferences, colors: { background: style.getPropertyValue('--background').trim(), text: style.getPropertyValue('--on-background').trim(), dark: theme === 'dark' || theme === 'system' && window.matchMedia('(prefers-color-scheme:dark)').matches } };
  }
  const token = useMemo(() => [...crypto.getRandomValues(new Uint8Array(16))].map(value => value.toString(16).padStart(2, '0')).join(''), [chapter.book.id, chapter.index, chapter.revision]);
  function outerScreen(direction: number) {
    outerInteraction.current = true;
    const atBoundary = direction > 0 ? window.scrollY + window.innerHeight >= document.documentElement.scrollHeight - 2 : window.scrollY <= 2;
    if (atBoundary) current.current.onBoundary(direction);
    else window.scrollBy({ top: direction * Math.max(60, readingViewport().height - 40), behavior: 'instant' });
  }
  useImperativeHandle(ref, () => ({
    screen: direction => { if (current.current.preferences.mode === 'scroll') outerScreen(direction); else frame.current?.contentWindow?.postMessage({ type: 'shenread-screen', token, direction }, '*'); },
    go: offset => frame.current?.contentWindow?.postMessage({ type: 'shenread-go', token, offset, fragment }, '*'),
  }), [token, fragment]);
  const source = useMemo(() => {
    const controller = `${location.origin}/reader-frame.js`.replaceAll('&', '&amp;').replaceAll('"', '&quot;');
    // Only our bundled controller executes. Author XHTML is sanitized in an opaque origin;
    // authenticated publication bytes are obtained exclusively by the parent resource broker.
    return `<!doctype html><html><head><meta charset="utf-8"><meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src blob: data:; font-src blob:; style-src blob: 'unsafe-inline'; script-src ${controller}; connect-src 'none'; form-action 'none'; base-uri 'none'; frame-src 'none'"></head><body><p>正在加载本章图文…</p><script data-token="${token}" src="${controller}"></script></body></html>`;
  }, [token]);
  useEffect(() => {
    const controller = new AbortController(); let disposed = false; let ready = false; let manifest: EpubManifest | undefined; let sent = false;
    let count = 0; let bytes = 0; const pending = new Set<number>();
    let viewportFrame = 0; let goFrame = 0; let scrollFrame = 0; outerInteraction.current = false;
    setHeight(readingViewport().height); setNoteOpen(false);
    const post = (data: Record<string, unknown>, transfer: Transferable[] = []) => frame.current?.contentWindow?.postMessage({ ...data, token }, '*', transfer);
    const sendViewport = () => {
      viewportFrame = 0; if (!sent || current.current.preferences.mode !== 'scroll' || !frame.current) return;
      const viewport = readingViewport();
      post({ type: 'shenread-viewport', top: Math.max(0, viewport.top - frame.current.getBoundingClientRect().top), height: viewport.height, user: outerInteraction.current && !document.querySelector('.reader-tool-dialog[open]') });
    };
    const viewportChanged = () => { if (!viewportFrame) viewportFrame = requestAnimationFrame(sendViewport); };
    const resize = () => { outerInteraction.current = false; if (current.current.preferences.mode === 'screen') setHeight(readingViewport().height); viewportChanged(); };
    const userAction = (event: Event) => {
      if (document.querySelector('.reader-tool-dialog[open]') || event.target instanceof Element && event.target.closest('input,textarea,select,button,dialog')) return;
      outerInteraction.current = true;
    };
    const initialize = () => {
      if (ready && manifest && !sent) {
        sent = true; post({ type: 'shenread-init', document: { href: chapter.epubHref, text: chapter.text, spans: chapter.spans || [], manifest }, preferences: framePreferences(), offset: current.current.offset, fragment });
      }
    };
    const message = (event: MessageEvent) => {
      if (event.source !== frame.current?.contentWindow || event.origin !== 'null' || event.data?.token !== token || disposed) return;
      const data = event.data;
      if (data.type === 'shenread-frame-ready') { ready = true; initialize(); }
      if (data.type === 'shenread-rendered') { current.current.onRendered(); viewportChanged(); }
      if (data.type === 'shenread-note-state' && typeof data.open === 'boolean') setNoteOpen(data.open);
      if (data.type === 'shenread-layout' && current.current.preferences.mode === 'scroll' && Number.isFinite(data.height) && data.height > 0 && data.height <= 10_000_000) { setHeight(Math.ceil(data.height)); viewportChanged(); }
      if (data.type === 'shenread-scroll-to' && current.current.preferences.mode === 'scroll' && Number.isFinite(data.y) && data.y >= 0 && data.y <= 10_000_000) {
        outerInteraction.current = false; cancelAnimationFrame(goFrame); cancelAnimationFrame(scrollFrame);
        goFrame = requestAnimationFrame(() => { scrollFrame = requestAnimationFrame(() => { if (!disposed && frame.current) window.scrollTo(0, window.scrollY + frame.current.getBoundingClientRect().top + data.y - readingViewport().top); }); });
      }
      if (data.type === 'shenread-outer-step' && (data.direction === 1 || data.direction === -1)) outerScreen(data.direction);
      if (data.type === 'shenread-outer-wheel' && current.current.preferences.mode === 'scroll' && Number.isFinite(data.delta)) {
        outerInteraction.current = true; const limit = readingViewport().height * 3;
        window.scrollBy({ top: Math.max(-limit, Math.min(limit, data.delta)), behavior: 'instant' });
      }
      if (data.type === 'shenread-offset' && Number.isSafeInteger(data.offset) && data.offset >= chapter.windowStart && data.offset <= chapter.windowStart + chapter.text.length) current.current.onChoose(data.offset);
      if (data.type === 'shenread-selection') {
        const selection = data.selection as EpubSelection | undefined;
        if (!selection) current.current.onSelection(undefined, !!data.unavailable);
        else if (selection.href === chapter.epubHref && Number.isSafeInteger(selection.offset) && Number.isSafeInteger(selection.endOffset) && selection.offset >= 0 && selection.endOffset <= chapter.text.length && selection.endOffset > selection.offset && selection.endOffset - selection.offset <= 4000 && chapter.text.slice(selection.offset, selection.endOffset) === selection.quote) current.current.onSelection(selection);
      }
      if (data.type === 'shenread-link' && typeof data.href === 'string' && data.href.length < 4096) {
        const target = manifest?.readingOrder.find(item => item.href === data.href.split('#')[0]);
        if (target) current.current.onLink(JSON.stringify({ index: target.index, href: data.href }));
      }
      if (data.type === 'shenread-boundary' && (data.direction === 1 || data.direction === -1)) current.current.onBoundary(data.direction);
      if (data.type === 'shenread-error') current.current.onError(typeof data.message === 'string' ? data.message : '本章图文暂时无法读取，请重试。');
      if (data.type === 'shenread-resource') {
        if (!manifest || !Number.isSafeInteger(data.id) || pending.has(data.id)) return;
        const declared = manifest.resources.find(resource => resource.href === data.href);
        if (!declared || ++count > 128 || bytes > 32 * 1024 * 1024 || pending.size >= 8) { post({ type: 'shenread-resource-result', id: data.id, error: 'EPUB 资源不在清单内或超过本章限制' }); return; }
        pending.add(data.id);
        void apiBytes('library/epub/resource', { bookId: chapter.book.id, revision: chapter.revision, href: declared.href }, controller.signal).then(result => {
          if (disposed) return; bytes += result.bytes.byteLength;
          if (bytes > 32 * 1024 * 1024 || result.bytes.byteLength > manifest!.maxResourceBytes || result.mediaType !== declared.mediaType) throw new Error('EPUB 资源声明或大小不匹配');
          post({ type: 'shenread-resource-result', id: data.id, ...result }, [result.bytes]);
        }).catch(error => { if (!disposed) post({ type: 'shenread-resource-result', id: data.id, error: messageOf(error) }); }).finally(() => pending.delete(data.id));
      }
    };
    window.addEventListener('message', message);
    window.addEventListener('scroll', viewportChanged, { passive: true }); window.addEventListener('resize', resize);
    window.addEventListener('wheel', userAction, { passive: true }); window.addEventListener('touchstart', userAction, { passive: true }); window.addEventListener('pointerdown', userAction, { passive: true });
    const params = new URLSearchParams({ id: chapter.book.id, revision: chapter.revision });
    void api<EpubManifest>(`library/epub/manifest?${params}`, undefined, controller.signal).then(value => {
      if (disposed) return;
      if (value.revision !== chapter.revision || value.bookId !== chapter.book.id || !value.resources.some(item => item.href === chapter.epubHref)) throw new Error('EPUB 清单与当前正文修订不匹配');
      manifest = value; initialize();
    }).catch(error => { if (!disposed) current.current.onError(messageOf(error)); });
    return () => { disposed = true; controller.abort(); cancelAnimationFrame(viewportFrame); cancelAnimationFrame(goFrame); cancelAnimationFrame(scrollFrame); window.removeEventListener('message', message); window.removeEventListener('scroll', viewportChanged); window.removeEventListener('resize', resize); window.removeEventListener('wheel', userAction); window.removeEventListener('touchstart', userAction); window.removeEventListener('pointerdown', userAction); current.current.onSelection(undefined); };
  }, [token, chapter.book.id, chapter.index, chapter.revision]);
  useEffect(() => {
    let pending = 0;
    const update = () => { cancelAnimationFrame(pending); pending = requestAnimationFrame(() => { outerInteraction.current = false; if (preferences.mode === 'screen') setHeight(readingViewport().height); frame.current?.contentWindow?.postMessage({ type: 'shenread-preferences', token, preferences: framePreferences() }, '*'); }); };
    const system = window.matchMedia('(prefers-color-scheme:dark)'); system.addEventListener('change', update); update();
    return () => { cancelAnimationFrame(pending); system.removeEventListener('change', update); };
  }, [preferences, token]);
  return <iframe key={token} ref={frame} title="EPUB 图文阅读" sandbox="allow-scripts" referrerPolicy="no-referrer" srcDoc={source} src={`about:blank#${token}`} className="reader-epub" data-note-open={noteOpen || undefined} style={{ height }} />;
}
