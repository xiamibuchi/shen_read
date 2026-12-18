import { useEffect, useRef, useState } from 'react';
import { api, messageOf } from './api';
import type { Chapter, SearchHit, SearchResult } from './types';

function hitTarget(hit: SearchHit, epub: boolean): { chapter: number; offset: number; exact: boolean } | undefined {
  const index = Number(hit.locator.chapterIndex);
  if (!Number.isInteger(index) || index < 0) return undefined;
  if (Number.isFinite(hit.webOffset) && hit.webOffset! >= 0) return { chapter: index, offset: hit.webOffset!, exact: true };
  const offset = hit.locator.offsetInChapter;
  if (!epub && typeof offset === 'number' && Number.isFinite(offset) && offset >= 0) return { chapter: index, offset, exact: true };
  return { chapter: index, offset: 0, exact: false };
}
export function ReaderSearch({ chapter, online, onGo, open }: { chapter: Chapter; online: boolean; open?: boolean; onGo: (index: number, offset: number) => void }) {
  const [query, setQuery] = useState(''); const [scope, setScope] = useState('book');
  const [result, setResult] = useState<SearchResult>(); const [lastQuery, setLastQuery] = useState('');
  const [error, setError] = useState(''); const [busy, setBusy] = useState(false);
  const request = useRef<AbortController | undefined>(undefined); const generation = useRef(0);
  useEffect(() => () => { ++generation.current; request.current?.abort(); }, []);
  useEffect(() => { ++generation.current; request.current?.abort(); request.current = undefined; setBusy(false); setResult(undefined); setError(''); }, [chapter.book.id, scope]);
  useEffect(() => {
    const visible = () => { if (document.hidden && request.current && !request.current.signal.aborted) { request.current.abort(); request.current = undefined; ++generation.current; setBusy(false); setError('页面已隐藏，搜索已暂停；返回后可重新搜索。'); } };
    document.addEventListener('visibilitychange', visible); return () => document.removeEventListener('visibilitychange', visible);
  }, []);
  return <details className="reader-search" open={open}><summary>书内搜索</summary><form onSubmit={async event => {
    event.preventDefault(); if (!query.trim()) return;
    const version = ++generation.current; request.current?.abort(); const controller = new AbortController(); request.current = controller;
    setBusy(true); setError(''); setResult(undefined); setLastQuery(query.trim());
    const params = new URLSearchParams({ id: chapter.book.id, q: query.trim() }); if (scope === 'chapter') params.set('chapter', String(chapter.index));
    try { const next = await api<SearchResult>(`library/search?${params}`, undefined, controller.signal); if (version === generation.current) { setResult(next); if (next.error) setError(next.error); } }
    catch (failure) { if (version === generation.current && !controller.signal.aborted) setError(messageOf(failure)); }
    finally { if (version === generation.current) { setBusy(false); request.current = undefined; } }
  }}><div className="filters"><label>关键词<input value={query} maxLength={128} required onChange={event => setQuery(event.target.value)} /></label><label>范围<select value={scope} onChange={event => setScope(event.target.value)}><option value="book">全书／已缓存章节</option><option value="chapter">当前章</option></select></label></div><div className="actions"><button className="button-primary" disabled={!online || busy || !query.trim()}>搜索</button>{busy && <button type="button" onClick={() => { ++generation.current; request.current?.abort(); request.current = undefined; setBusy(false); }}>停止搜索</button>}</div></form>
    <p className="hint">网络书只检索已有缓存，不会为搜索自动下载全书。搜索结果的屏幕页码不会作为跨端坐标。</p>
    {busy && <p role="status">正在搜索…</p>}{error && <p role="alert" className="error">{error}</p>}
    {result && <><p>“{lastQuery}” · {result.hits.length} 个结果 · 已检查 {result.scannedChapters} / {result.totalChapters} 章 · 缓存 {result.cachedChapters} 章{result.limited ? ' · 结果已达本次上限，可缩小范围' : ''}</p>
      {!result.hits.length && !result.error && <p>本次搜索范围内未找到结果。</p>}
      <div className="list search-results">{result.hits.map(hit => {
        const target = hitTarget(hit, chapter.format.startsWith('epub'));
        const start = Math.max(0, Math.min(hit.excerpt.length, hit.matchStart)); const end = Math.max(start, Math.min(hit.excerpt.length, hit.matchEnd));
        return <button key={hit.id} disabled={!online || !target} onClick={() => { if (target) onGo(target.chapter, target.offset); }}><strong>{hit.chapterTitle}</strong><span>{hit.excerpt.slice(0, start)}<mark>{hit.excerpt.slice(start, end)}</mark>{hit.excerpt.slice(end)}</span><small>{target?.exact ? '跳到匹配位置' : '打开所在章节，精确文字定位暂不可用'}</small></button>;
      })}</div></>}
  </details>;
}
