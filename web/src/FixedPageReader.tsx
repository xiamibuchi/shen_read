import { useEffect, useLayoutEffect, useRef, useState } from 'react';
import { api, messageOf } from './api';
import { saveManualHandoff } from './reading-handoff';
import { AuthorizedImage } from './AuthorizedImage';
import { ProgressNotice, ProgressPanel } from './ProgressPanel';
import { ReaderTopbar, ReaderTools, ReaderToolDialog } from './ReaderChrome';
import type { Chapter, Locator } from './types';
import { useWebProgress } from './useWebProgress';

const SEGMENT_SIZE = 12;
const ZOOMS = [0, 100, 125, 150, 200, 250];
type ComicMode = 'ltr' | 'rtl' | 'strip';
type Panel = 'jump' | 'appearance' | 'progress';
const PANEL_NAMES = { jump: '跳转页码', appearance: '阅读外观', progress: '跨端接续' };

type Props = {
  chapter: Chapter; online: boolean; sameSession: boolean; busy: boolean;
  progressVersion: number; progressLive: boolean; onBack: () => void; onContinue: () => void;
};

export function FixedPageReader({ chapter, online, sameSession, busy, progressVersion, progressLive, onBack, onContinue }: Props) {
  const count = chapter.pageCount ?? 0;
  const comic = chapter.format === 'comic';
  const modeKey = JSON.stringify(['shenread-comic-mode', chapter.originScope, chapter.book.id]);
  const [mode, setMode] = useState<ComicMode>(() => {
    try {
      const saved = localStorage.getItem(modeKey);
      if (saved === 'rtl' || saved === 'strip') return saved;
    } catch { return 'ltr'; }
    return 'ltr';
  });
  const [current, setCurrent] = useState(chapter.index);
  const [start, setStart] = useState(chapter.index);
  const [zoom, setZoom] = useState(0);
  const [jump, setJump] = useState(String(chapter.index + 1));
  const [panel, setPanel] = useState<Panel>();
  const [stripEnd, setStripEnd] = useState(chapter.index + SEGMENT_SIZE);
  const [ratios, setRatios] = useState<Record<number, number>>({});
  const [message, setMessage] = useState('');
  const [error, setError] = useState('');
  const [saving, setSaving] = useState(false);
  const [loadedPage, setLoadedPage] = useState<number>();
  const viewport = useRef<HTMLDivElement>(null);
  const morePages = useRef<HTMLDivElement>(null);
  const base = useRef(chapter.basePosition);
  const readingAction = useRef(false);
  const lastRecorded = useRef<number | undefined>(undefined);
  const readyPages = useRef(new Set<number>());
  const strip = comic && mode === 'strip';
  const end = Math.min(count, stripEnd);
  const warmNeighbors = comic && !strip && (loadedPage === current || readyPages.current.has(current));
  const pages = strip ? Array.from({ length: Math.max(0, end - start) }, (_, ordinal) => start + ordinal)
    : (warmNeighbors ? [current - 1, current, current + 1] : [current]).filter(index => index >= 0 && index < count);
  const progress = useWebProgress(chapter.originScope, chapter.book.id, online, locator => { base.current = locator; }, progressVersion, progressLive);

  function position(index: number) {
    return { chapter: index, offset: 0, revision: chapter.revision };
  }
  function record(index: number) {
    setLoadedPage(index);
    if (!readingAction.current || lastRecorded.current === index || !sameSession || !progress.enabled) return;
    lastRecorded.current = index;
    progress.record(position(index));
  }
  function go(target: number, action = true) {
    if (!Number.isInteger(target) || target < 0 || target >= count || busy || !sameSession) return;
    const withinStrip = strip && target >= start && target < end && action;
    readingAction.current = action;
    lastRecorded.current = undefined;
    if (withinStrip) {
      viewport.current?.querySelector<HTMLElement>(`[data-page="${target}"]`)?.scrollIntoView({ block: 'start' });
    } else {
      setStart(target); setStripEnd(target + SEGMENT_SIZE);
    }
    setCurrent(target);
    setLoadedPage(undefined);
    if ((withinStrip || !strip) && readyPages.current.has(target) && pages.includes(target)) record(target);
  }
  useLayoutEffect(() => {
    if (viewport.current) { viewport.current.scrollTop = 0; viewport.current.scrollLeft = 0; }
  }, [start, strip]);
  useEffect(() => {
    const sentinel = morePages.current;
    if (!strip || end >= count || !sentinel || !sameSession || typeof IntersectionObserver === 'undefined') return;
    const observer = new IntersectionObserver(entries => {
      if (entries.some(entry => entry.isIntersecting)) setStripEnd(end + SEGMENT_SIZE);
    }, { root: viewport.current, rootMargin: '400px 0px' });
    observer.observe(sentinel);
    return () => observer.disconnect();
  }, [strip, end, count, sameSession]);
  useEffect(() => {
    const handle = (event: KeyboardEvent) => {
      if (panel || event.defaultPrevented || event.metaKey || event.ctrlKey || event.altKey ||
        (event.target instanceof HTMLElement && event.target.closest('button,input,select,textarea,summary,a,[contenteditable]'))) return;
      const direction = mode === 'rtl' ? -1 : 1;
      const step = event.key === 'ArrowLeft' ? -direction : event.key === 'ArrowRight' ? direction
        : !strip && event.key === 'PageUp' ? -1 : !strip && event.key === 'PageDown' ? 1 : 0;
      if (step) { event.preventDefault(); go(current + step); }
    };
    window.addEventListener('keydown', handle);
    return () => window.removeEventListener('keydown', handle);
  });
  function observeScroll() {
    const view = viewport.current;
    if (!strip || !view || !sameSession) return;
    if (typeof IntersectionObserver === 'undefined' && end < count &&
        view.scrollTop + view.clientHeight >= view.scrollHeight - 400) setStripEnd(end + SEGMENT_SIZE);
    if (!readingAction.current) return;
    const top = view.getBoundingClientRect().top + 20;
    let first = 0;
    let last = pages.length;
    while (first < last) {
      const middle = Math.floor((first + last) / 2);
      if (view.children[middle].getBoundingClientRect().bottom <= top) first = middle + 1;
      else last = middle;
    }
    const atEnd = end === count && view.scrollTop > 0 && view.scrollTop + view.clientHeight >= view.scrollHeight - 2;
    const index = atEnd ? end - 1 : pages[first];
    if (index === undefined || index === current) return;
    setCurrent(index);
    if (readyPages.current.has(index)) record(index);
  }
  function openPanel(value: Panel) {
    if (value === 'jump') setJump(String(current + 1));
    setPanel(value);
  }
  async function save() {
    setMessage(''); setError(''); setSaving(true);
    try {
      if (progress.enabled) {
        await progress.syncNow(position(current));
      } else {
        base.current = await saveManualHandoff(chapter.book.id, position(current), base.current);
        setMessage('位置已保存到手机。');
      }
    } catch (failure) { setError(messageOf(failure)); }
    finally { setSaving(false); }
  }
  const previousButton = <button disabled={busy || !sameSession || current === 0} onClick={() => go(current - 1)}>上一页</button>;
  const nextButton = <button disabled={busy || !sameSession || current + 1 >= count} onClick={() => go(current + 1)}>下一页</button>;
  const attention = !!(error || progress.error || progress.state?.status === 'CONFLICT' || progress.state?.status === 'AVAILABLE');

  return <section className="reader-page fixed-reader" aria-label={comic ? '漫画阅读' : 'PDF 阅读'}>
    <ReaderTopbar title={chapter.book.name} onBack={onBack} />
    {panel !== 'progress' && <ProgressNotice progress={progress} onOpen={() => openPanel('progress')} />}
    <ReaderTools active={panel} onOpen={openPanel} tools={[
      { id: 'jump', label: '跳转页码', icon: 'TOC' },
      { id: 'appearance', label: '阅读外观', icon: 'APPEARANCE' },
      { id: 'progress', label: attention ? '接续与阅读提醒' : '跨端接续', icon: 'SWAP', attention },
    ]} />
    <div ref={viewport} className={`reader-stage fixed-viewport${strip ? ' fixed-strip' : zoom === 0 ? ' fixed-fit-page' : ''}`} tabIndex={0}
      aria-label="页面内容" onScroll={observeScroll} onWheel={() => { readingAction.current = true; }}
      onPointerDown={() => { readingAction.current = true; }} onKeyDown={event => {
        if (['ArrowUp', 'ArrowDown', 'PageUp', 'PageDown', ' '].includes(event.key)) readingAction.current = true;
      }}>
      {sameSession && pages.map(index => <div key={index} data-page={index} className="fixed-sheet" hidden={!strip && index !== current}
        style={strip ? { aspectRatio: ratios[index] ?? 2 / 3 } : { width: `${zoom || 100}%` }}>
        <AuthorizedImage path={`library/page-image?${new URLSearchParams({ id: chapter.book.id, revision: chapter.revision, page: String(index) })}`}
          alt={`第 ${index + 1} 页`} lazy={strip} releaseOutside={strip} page onLoad={event => {
            const { naturalWidth, naturalHeight } = event.currentTarget;
            if (naturalWidth > 0 && naturalHeight > 0) {
              const ratio = naturalWidth / naturalHeight;
              setRatios(known => known[index] === ratio ? known : { ...known, [index]: ratio });
            }
            readyPages.current.add(index);
            if (index === current) record(index);
          }} />
      </div>)}
      {strip && sameSession && end < count && <div key={end} ref={morePages} className="fixed-more-pages" aria-hidden="true" />}
    </div>
    <footer className="reader-footer">
      <nav aria-label="页码导航">
        {!strip && (mode === 'rtl' ? nextButton : previousButton)}
        <button aria-label={`跳转页码，当前第 ${current + 1} 页，共 ${count} 页`} aria-haspopup="dialog"
          onClick={() => openPanel('jump')}>{current + 1} / {count}</button>
        {!strip && (mode === 'rtl' ? previousButton : nextButton)}
      </nav>
      {attention && <button className="reader-sync-status" onClick={() => openPanel('progress')}>查看接续状态</button>}
    </footer>
    <ReaderToolDialog title={panel ? PANEL_NAMES[panel] : '阅读工具'} open={!!panel} onClose={() => setPanel(undefined)}>
      {panel === 'jump' && <form className="fixed-jump" onSubmit={event => { event.preventDefault(); go(Number(jump) - 1); setPanel(undefined); }}>
        <label>页码<input type="number" min="1" max={count} required value={jump} onChange={event => setJump(event.target.value)} /></label>
        <button className="button-primary" disabled={busy || !sameSession}>跳转</button>
      </form>}
      {panel === 'appearance' && <section className="reader-preferences">
        {comic && <label>阅读方式<select value={mode} onChange={event => {
          const value = event.target.value as ComicMode;
          setMode(value); go(current, false);
          try { localStorage.setItem(modeKey, value); } catch { return; }
        }}><option value="ltr">从左往右</option><option value="rtl">从右往左</option><option value="strip">条漫滚动</option></select></label>}
        {!strip && <label>缩放<select value={zoom} onChange={event => setZoom(Number(event.target.value))}>
          {ZOOMS.map(value => <option key={value} value={value}>{value === 0 ? '适合整页' : value === 100 ? '适应宽度' : `${value}%`}</option>)}
        </select></label>}
      </section>}
      {panel === 'progress' && <section>
        <ProgressPanel progress={progress} online={online && !busy} onContinue={() => { setPanel(undefined); onContinue(); }} />
        <button disabled={!online || busy || saving || loadedPage !== current || (progress.enabled && (!progress.ready || progress.busy))}
          onClick={() => void save()}>{progress.enabled ? '立即保存接续位置' : '保存位置，回手机接续'}</button>
        {message && <p role="status">{message}</p>}{error && <p className="error" role="alert">{error}</p>}
      </section>}
    </ReaderToolDialog>
  </section>;
}
