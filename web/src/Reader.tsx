import { useEffect, useMemo, useRef, useState } from 'react';
import { api, messageOf } from './api';
import { saveManualHandoff } from './reading-handoff';
import type { Book, Chapter, EpubSelection, Locator } from './types';
import { readPreferences, writePreferences, type ReadingPreferences } from './reading-preferences';
import { ReaderSearch } from './ReaderSearch';
import { ReaderNotes } from './ReaderNotes';
import { EpubFrame, type EpubFrameHandle } from './EpubFrame';
import { useWebProgress } from './useWebProgress';
import { ProgressNotice, ProgressPanel } from './ProgressPanel';
import { adjacentWindow } from './reading-window';
import { ReaderTopbar, ReaderTools, ReaderToolDialog } from './ReaderChrome';
import { readingViewport } from './reading-viewport';
import { useWebTheme, type WebTheme } from './web-theme';

type Pending = { revision: string; chapter: number; offset: number };
const storageKey = (id: string, scope: string | undefined) => `shenread-web-pending:${JSON.stringify([scope, id])}`;
function loadPending(id: string, scope: string | undefined): Pending | undefined {
  try { const saved = localStorage.getItem(storageKey(id, scope)); return saved ? JSON.parse(saved) : undefined; } catch { return undefined; }
}
function savePending(id: string, scope: string | undefined, value?: Pending) {
  try { if (value) localStorage.setItem(storageKey(id, scope), JSON.stringify(value)); else localStorage.removeItem(storageKey(id, scope)); } catch { /* Reading still works when browser storage is full or disabled. */ }
}

export function Reader({ chapter, busy, online, syncScope, onOpen, onBack, onUpdate, progressVersion = 0, progressLive = false, notesVersion = 0, contentVersion = 0 }: {
  chapter: Chapter; busy: boolean; online: boolean; syncScope?: string; onOpen: (book: Book, index?: number, offset?: number, restorePending?: boolean) => void;
  onBack: () => void; onUpdate: (id: string, index: number, base: Locator) => void;
  progressVersion?: number; progressLive?: boolean; notesVersion?: number; contentVersion?: number;
}) {
  const [offset, setOffset] = useState(chapter.resumeOffset);
  const [message, setMessage] = useState('');
  const [error, setError] = useState('');
  const [saving, setSaving] = useState(false);
  const [elsewhere, setElsewhere] = useState<Pending>();
  const [contentChanged, setContentChanged] = useState(false); const lastContent = useRef(contentVersion);
  const [epubSelection, setEpubSelection] = useState<EpubSelection>(); const [selectionUnavailable, setSelectionUnavailable] = useState(false);
  const [epubFailure, setEpubFailure] = useState(''); const [epubTarget, setEpubTarget] = useState<{ href: string; fragment: string }>();
  const [savedPreferences, setPreferences] = useState(readPreferences);
  const [theme, setTheme] = useWebTheme();
  const preferences = useMemo(() => ({ ...savedPreferences, theme }), [savedPreferences, theme]);
  const [panel, setPanel] = useState<'toc' | 'search' | 'notes' | 'appearance' | 'progress'>();
  const panelDialog = useRef<HTMLDialogElement>(null);
  const panelNames = { toc: '目录', search: '书内搜索', notes: '书签与批注', appearance: '阅读外观', progress: '跨端接续' };
  const reader = useRef<HTMLElement>(null);
  const epubFrame = useRef<EpubFrameHandle>(null);
  const interaction = useRef(false);
  const backwardWindow = useRef<{ chapter: number; offset: number } | undefined>(undefined);
  const generation = useRef(0);
  const lastPending = useRef('');
  const progress = useWebProgress(syncScope, chapter.book.id, online, base => {
    onUpdate(chapter.book.id, chapter.index, base);
    const pending = loadPending(chapter.book.id, syncScope);
    if (pending && pending.chapter === base.chapterIndex && pending.offset === (base.offsetInChapter ?? base.offset) && pending.revision === base.revision) {
      savePending(chapter.book.id, syncScope); lastPending.current = '';
      setMessage('当前位置已保存至手机。');
    }
  }, progressVersion, progressLive);
  useEffect(() => { setContentChanged(false); lastContent.current = contentVersion; }, [chapter.navigationVersion]);
  useEffect(() => { if (lastContent.current !== contentVersion) { lastContent.current = contentVersion; setContentChanged(true); } }, [contentVersion]);
  const navigation = useRef({ chapter, onOpen, busy, online }); navigation.current = { chapter, onOpen, busy, online };
  useEffect(() => { writePreferences(preferences); }, [preferences]);
  function updatePreference<K extends keyof ReadingPreferences>(key: K, value: ReadingPreferences[K]) {
    interaction.current = false;
    if (key === 'theme') { setTheme(value as WebTheme); return; }
    setPreferences(current => ({ ...current, [key]: value }));
  }
  function screen(direction: number) {
    const element = reader.current; const current = navigation.current;
    if (current.chapter.epubHref && epubFrame.current) { epubFrame.current.screen(direction); return; }
    if (!element) return;
    interaction.current = true;
    const viewport = readingViewport();
    const atBoundary = direction > 0 ? window.scrollY + window.innerHeight >= document.documentElement.scrollHeight - 2 : window.scrollY <= 2;
    if (atBoundary && current.online && !current.busy) {
      const nextWindow = adjacentWindow(current.chapter, direction);
      if (nextWindow !== undefined) {
        backwardWindow.current = direction < 0 ? { chapter: current.chapter.index, offset: nextWindow } : undefined;
        current.onOpen(current.chapter.book, current.chapter.index, nextWindow); return;
      }
      const at = current.chapter.chapters.findIndex(item => item.index === current.chapter.index) + direction;
      const target = current.chapter.chapters[at];
      if (target) { current.onOpen(current.chapter.book, target.index, 0); return; }
    }
    window.scrollBy({ top: direction * Math.max(60, viewport.height - 40), behavior: 'instant' });
  }
  useEffect(() => {
    const key = (event: KeyboardEvent) => {
      if (event.altKey || event.ctrlKey || event.metaKey || event.defaultPrevented || panelDialog.current?.open) return;
      const target = event.target instanceof Element ? event.target : null;
      if (target?.closest('input,textarea,select,button,a,summary,[contenteditable="true"]')) return;
      if ([' ', 'ArrowRight', 'PageDown', 'ArrowLeft', 'PageUp'].includes(event.key)) {
        event.preventDefault(); screen(['ArrowLeft', 'PageUp'].includes(event.key) || event.key === ' ' && event.shiftKey ? -1 : 1);
      }
    };
    document.addEventListener('keydown', key); return () => document.removeEventListener('keydown', key);
  }, []);
  useEffect(() => {
    ++generation.current; interaction.current = false; setError(''); setMessage(''); setSaving(false); setElsewhere(undefined);
    setEpubFailure(''); setEpubSelection(undefined); setSelectionUnavailable(false);
    const pending = loadPending(chapter.book.id, syncScope);
    const sameChapter = pending?.revision === chapter.revision && pending.chapter === chapter.index;
    const withinWindow = !progress.enabled && chapter.restorePending !== false && sameChapter && pending.offset >= chapter.windowStart && pending.offset <= chapter.windowStart + chapter.text.length;
    const at = withinWindow ? pending.offset : chapter.resumeOffset;
    setOffset(at);
    if (chapter.readingAction) choose(at);
    if (withinWindow) setMessage('已恢复此浏览器上次尚未交接的位置。');
    else if (chapter.restorePending !== false && sameChapter && pending.offset !== chapter.resumeOffset) { setElsewhere(pending); setMessage('此浏览器另有待提交位置，可选择恢复。'); }
    else if (pending && pending.revision !== chapter.revision) setMessage('正文版本已变化，旧的待交接记录已保留，请重新选择可靠位置。');
    const backToWindowEnd = backwardWindow.current?.chapter === chapter.index && backwardWindow.current.offset === chapter.resumeOffset;
    backwardWindow.current = undefined;
    const frame = requestAnimationFrame(() => {
      if (backToWindowEnd && reader.current) { window.scrollTo(0, document.documentElement.scrollHeight); return; }
      if (chapter.epubHref && epubFrame.current) { epubFrame.current.go(at); return; }
      const lines = [...(reader.current?.querySelectorAll<HTMLElement>('[data-offset]') || [])];
      const line = lines.reverse().find(p => Number(p.dataset.offset) <= at);
      if (reader.current && line) window.scrollTo(0, window.scrollY + line.getBoundingClientRect().top - readingViewport().top);
    });
    return () => { ++generation.current; cancelAnimationFrame(frame); };
  }, [chapter.book.id, chapter.index, chapter.revision, chapter.windowStart, chapter.navigationVersion, syncScope]);

  useEffect(() => {
    let frame = 0;
    const userAction = (event: Event) => {
      if (panelDialog.current?.open || (event.target instanceof Element && event.target.closest('input,textarea,select,button,a,dialog'))) return;
      interaction.current = true;
    };
    const scroll = () => {
      if (!reader.current || !interaction.current || panelDialog.current?.open || frame) return;
      frame = requestAnimationFrame(() => {
        frame = 0; const top = readingViewport().top;
        const line = [...(reader.current?.querySelectorAll<HTMLElement>('[data-offset]') || [])].find(p => p.getBoundingClientRect().bottom > top + 8);
        if (line) choose(Number(line.dataset.offset));
      });
    };
    window.addEventListener('wheel', userAction, { passive: true }); window.addEventListener('touchstart', userAction, { passive: true });
    window.addEventListener('pointerdown', userAction, { passive: true }); window.addEventListener('scroll', scroll, { passive: true });
    return () => { cancelAnimationFrame(frame); window.removeEventListener('wheel', userAction); window.removeEventListener('touchstart', userAction); window.removeEventListener('pointerdown', userAction); window.removeEventListener('scroll', scroll); };
  }, [chapter.book.id, chapter.index, chapter.revision, chapter.windowStart, chapter.navigationVersion]);

  function choose(at: number) {
    interaction.current = true; setOffset(at); setMessage(progress.enabled ? '当前位置已进入待同步队列。' : '此位置尚未交给手机。');
    const key = `${chapter.book.id}:${chapter.revision}:${chapter.index}:${at}`;
    if (lastPending.current !== key) { lastPending.current = key; savePending(chapter.book.id, syncScope, { revision: chapter.revision, chapter: chapter.index, offset: at }); progress.record({ revision: chapter.revision, chapter: chapter.index, offset: at }); }
  }
  async function handoff() {
    if (progress.enabled) { await progress.syncNow({ revision: chapter.revision, chapter: chapter.index, offset }); return; }
    const requestGeneration = generation.current;
    setSaving(true); setError('');
    try {
      const base = await saveManualHandoff(chapter.book.id, {
        chapter: chapter.index,
        offset,
        revision: chapter.revision,
      }, chapter.basePosition);
      if (requestGeneration !== generation.current) return;
      onUpdate(chapter.book.id, chapter.index, base); savePending(chapter.book.id, syncScope); lastPending.current = '';
      setMessage('位置已保存到手机，可在手机重新打开图书接续。');
    } catch (failure) { if (requestGeneration === generation.current) setError(messageOf(failure)); }
    finally { if (requestGeneration === generation.current) setSaving(false); }
  }
  const lines: { text: string; offset: number }[] = [];
  let next = chapter.windowStart;
  for (const text of chapter.text.split('\n')) { lines.push({ text, offset: next }); next += text.length + 1; }
  const indexInToc = chapter.chapters.findIndex(item => item.index === chapter.index);
  const currentChapter = chapter.chapters[indexInToc];
  const attention = !!(error || progress.error || progress.state?.status === 'CONFLICT' || progress.state?.status === 'AVAILABLE' || contentChanged || elsewhere);
  const syncLabel = progress.state?.status === 'CONFLICT' ? '请选择接续位置' : progress.state?.status === 'AVAILABLE' ? '有新接续位置' : !online ? '离线 · 位置已保留' : progress.queued ? '阅读位置待同步' : progress.enabled ? '自动接续已开启' : '手动接续';
  function go(index: number, at: number) { setPanel(undefined); onOpen(chapter.book, index, at); }
  return <section className="reader-page" aria-label="图书阅读">
    <ReaderTopbar title={chapter.book.name} subtitle={currentChapter?.title} onBack={onBack} />
    {panel !== 'progress' && <ProgressNotice progress={progress} onOpen={() => setPanel('progress')} />}
    <ReaderTools active={panel} onOpen={setPanel} tools={[
      { id: 'toc', label: '目录', icon: 'TOC' }, { id: 'search', label: '搜索', icon: 'SEARCH' },
      { id: 'notes', label: '书签与批注', icon: 'BOOKMARK', preserveSelection: true },
      { id: 'appearance', label: '阅读外观', icon: 'APPEARANCE' },
      { id: 'progress', label: attention ? '接续与阅读提醒' : '跨端接续', icon: 'SWAP', attention },
    ]} />
    <div className="reader-stage">
    {chapter.epubHref && !epubFailure ? <EpubFrame ref={epubFrame} chapter={chapter} offset={offset} preferences={preferences} fragment={epubTarget?.href === chapter.epubHref ? epubTarget.fragment : undefined} onChoose={choose}
      onSelection={(selection, unavailable) => { setEpubSelection(selection); setSelectionUnavailable(!!unavailable); }}
      onLink={encoded => { const target = JSON.parse(encoded) as { index: number; href: string }; const [path, fragment] = target.href.split('#'); if (chapter.chapters.some(item => item.index === target.index)) { setEpubTarget({ href: path, fragment: fragment ? '#' + fragment : '' }); onOpen(chapter.book, target.index, 0); } }}
      onBoundary={direction => { const target = chapter.chapters[indexInToc + direction]; if (target && online && !busy) onOpen(chapter.book, target.index, 0); else setMessage(direction > 0 ? '已到最后一章。' : '已到第一章。'); }} onRendered={() => setEpubTarget(undefined)} onError={setEpubFailure} /> : <article className="reader-text" aria-label="阅读正文" ref={reader} style={{ paddingInline: `${preferences.margin}em`, fontSize: preferences.fontSize, lineHeight: preferences.lineHeight, fontFamily: preferences.font === 'serif' ? '"Noto Serif CJK SC","Songti SC","SimSun",serif' : 'system-ui,sans-serif' }}>
      {lines.map(line => <p key={line.offset} data-offset={line.offset} tabIndex={0}
        className={offset >= line.offset && offset <= line.offset + line.text.length ? 'current' : ''}
        onClick={() => choose(line.offset)} onKeyDown={event => { if (event.key === 'Enter') choose(line.offset); }}>{line.text || '\u00a0'}</p>)}
    </article>}

    </div>
    <div className="reader-footer">
      <nav aria-label="章节导航">
        <button disabled={busy || !online || indexInToc <= 0} onClick={() => onOpen(chapter.book, chapter.chapters[indexInToc - 1].index, 0)}>上一章</button>
        <span>{indexInToc + 1} / {chapter.chapters.length}</span>
        {chapter.windowStart + chapter.text.length < chapter.chapterLength && <button disabled={busy || !online} onClick={() => onOpen(chapter.book, chapter.index, chapter.windowStart + chapter.text.length)}>继续本章</button>}
        <button disabled={busy || !online || indexInToc >= chapter.chapters.length - 1} onClick={() => onOpen(chapter.book, chapter.chapters[indexInToc + 1].index, 0)}>下一章</button>
      </nav>
      {preferences.mode === 'screen' && <nav aria-label="按屏翻页"><button onClick={() => screen(-1)}>上一屏</button><button onClick={() => screen(1)}>下一屏</button></nav>}
      <button className="reader-sync-status" onClick={() => setPanel('progress')}>{syncLabel}</button>
    </div>
    <ReaderToolDialog title={panel ? panelNames[panel] : '阅读工具'} open={!!panel} onClose={() => setPanel(undefined)} dialogRef={panelDialog}>
        <section hidden={panel !== 'toc'} className="reader-toc" aria-label="目录">
          {chapter.chapters.map(item => <button key={item.index} aria-current={item.index === chapter.index ? 'location' : undefined} disabled={busy || !online} onClick={() => go(item.index, 0)}>{item.title}</button>)}
        </section>
        <div hidden={panel !== 'search'}><ReaderSearch open={panel === 'search'} chapter={chapter} online={online} onGo={go} /></div>
        <div hidden={panel !== 'notes'}><ReaderNotes open={panel === 'notes'} chapter={chapter} offset={offset} online={online} reader={reader} refreshVersion={notesVersion} epubSelection={epubSelection} selectionUnavailable={selectionUnavailable} onGo={go} /></div>
        <section hidden={panel !== 'appearance'} className="reader-preferences">
      <label>字号 {preferences.fontSize}<input type="range" min={10} max={40} value={preferences.fontSize} onChange={event => updatePreference('fontSize', Number(event.target.value))} /></label>
      <label>行距 {preferences.lineHeight.toFixed(1)}<input type="range" min={1.2} max={2.6} step={0.1} value={preferences.lineHeight} onChange={event => updatePreference('lineHeight', Number(event.target.value))} /></label>
      <label>页边距 {preferences.margin} em<input type="range" min={0} max={4} step={0.25} value={preferences.margin} onChange={event => updatePreference('margin', Number(event.target.value))} /></label>
      <label>字体<select value={preferences.font} onChange={event => updatePreference('font', event.target.value as ReadingPreferences['font'])}><option value="publication">原书字体</option><option value="sans">系统黑体</option><option value="serif">系统宋体</option></select></label>
      <label>主题<select value={preferences.theme} onChange={event => updatePreference('theme', event.target.value as ReadingPreferences['theme'])}><option value="system">跟随系统</option><option value="light">浅色</option><option value="dark">深色</option></select></label>
      <label>阅读方式<select value={preferences.mode} onChange={event => updatePreference('mode', event.target.value as ReadingPreferences['mode'])}><option value="scroll">连续滚动</option><option value="screen">按屏翻页</option></select></label>

          <p className="hint">主题应用于整个网页，设置保存在当前浏览器。空格、方向键或 PageUp / PageDown 可按屏翻页。</p>
        </section>
        <section hidden={panel !== 'progress'}>
          <button className="button-primary" disabled={busy || saving || !online || progress.enabled && (!progress.ready || progress.busy)} onClick={() => void handoff()}>{progress.enabled ? '立即保存接续位置' : '保存位置，回手机接续'}</button>
          {message && <p role="status">{message}</p>}
          {error && <p role="alert" className="error">{error}</p>}
          {!online && <p role="status">连接暂不可用，已加载的正文和所选位置会保留。</p>}
          {elsewhere && <button disabled={busy || !online} onClick={() => go(elsewhere.chapter, elsewhere.offset)}>恢复本地待交接位置</button>}
          {contentChanged && <p role="status">正文或目录有更新，当前阅读位置已保留。<button disabled={!online || busy} onClick={() => { setPanel(undefined); onOpen(chapter.book, undefined, undefined, false); }}>重新打开最新正文</button></p>}
          {chapter.layoutNotice && <p className="hint">{chapter.layoutNotice}</p>}
          {epubFailure && <p role="alert">图文渲染暂时不可用：{epubFailure}。当前使用原文阅读。</p>}
          <ProgressPanel progress={progress} online={online} onContinue={() => { setPanel(undefined); onOpen(chapter.book, undefined, undefined, false); }} />
        </section>
    </ReaderToolDialog>
  </section>;
}
