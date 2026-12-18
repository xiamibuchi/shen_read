import { useEffect, useRef, useState } from 'react';
import { api, messageOf } from './api';

type Hit = { id: string; name: string; author: string; sourceName: string; intro?: string; sourceType: number };
type Search = { id: string; state: string; results: Hit[]; completedSources: number; totalSources: number; failedSources: number; error?: string };
export function Catalog({ online, onAdded }: { online: boolean; onAdded: () => void }) {
  const [keyword, setKeyword] = useState(''); const [task, setTask] = useState<Search>();
  const [detail, setDetail] = useState<Hit>(); const [busy, setBusy] = useState(false);
  const [error, setError] = useState(''); const [message, setMessage] = useState('');
  const generation = useRef(0);
  useEffect(() => () => { ++generation.current; }, []);
  useEffect(() => {
    if (!online || task?.state !== 'running') return;
    const controller = new AbortController(); let timer: ReturnType<typeof setTimeout>;
    const poll = async () => {
      try { const value = await api<Search>(`search/task?id=${encodeURIComponent(task.id)}`, undefined, controller.signal); if (!controller.signal.aborted) { setTask(value); timer = setTimeout(poll, 1200); } }
      catch (failure) { if (!controller.signal.aborted) setError(messageOf(failure)); }
    };
    timer = setTimeout(poll, 800); return () => { controller.abort(); clearTimeout(timer); };
  }, [online, task?.id, task?.state]);
  async function start() {
    const at = ++generation.current; setBusy(true); setError(''); setMessage(''); setDetail(undefined);
    try { const value = await api<Search>('search/start', { keyword, timeoutSeconds: 20 }); if (at === generation.current) setTask(value); }
    catch (failure) { if (at === generation.current) setError(messageOf(failure)); }
    finally { if (at === generation.current) setBusy(false); }
  }
  async function action(hit: Hit, add: boolean) {
    if (!task) return; const at = generation.current; setBusy(true); setError('');
    try {
      if (add) { const result = await api<{ existing: boolean }>('search/add', { taskId: task.id, hitId: hit.id }); if (at === generation.current) { setMessage(result.existing ? '图书已在书架，已恢复显示并保留原有阅读数据。' : '已加入手机书架，可返回书架打开阅读。'); onAdded(); } }
      else { const value = await api<Hit>('search/detail', { taskId: task.id, hitId: hit.id }); if (at === generation.current) setDetail(value); }
    } catch (failure) { if (at === generation.current) setError(messageOf(failure)); }
    finally { if (at === generation.current) setBusy(false); }
  }
  async function stop() {
    if (!task) return; setBusy(true); setError('');
    try { setTask(await api<Search>('search/cancel', { id: task.id })); }
    catch (failure) { setError(messageOf(failure)); } finally { setBusy(false); }
  }
  return <section><h2>在线搜书</h2><p className="hint">由手机使用已启用书源搜索，最多同时检查前 100 个书源；不会自动把搜索结果加入书架。</p>
    <form className="actions catalog-search" onSubmit={event => { event.preventDefault(); void start(); }}>
      <label>书名或作者<input value={keyword} maxLength={128} onChange={event => setKeyword(event.target.value)} /></label>
      <button className="button-primary" disabled={!online || busy || task?.state === 'running' || !keyword.trim()}>搜索</button>
      {task?.state === 'running' && <button type="button" disabled={!online || busy} onClick={() => void stop()}>停止搜索，保留结果</button>}
    </form>
    {task && <p role="status">已检查 {task.completedSources}/{task.totalSources} 个书源，失败 {task.failedSources} 个 · {task.state === 'running' ? '搜索中' : task.state === 'cancelled' ? '已停止' : '搜索结束'}</p>}
    {(error || task?.error) && <p role="alert" className="error">{error || task?.error}</p>}{message && <p role="status">{message}</p>}
    {detail && <details open><summary>{detail.name} · {detail.author}</summary><p>{detail.intro || '此书源未提供简介。'}</p><button className="button-primary" disabled={!online || busy} onClick={() => void action(detail, true)}>加入手机书架</button></details>}
    <div className="book-grid">{task?.results.map(hit => <article className="book-card" key={hit.id}><h3>{hit.name}</h3><p>{hit.author}</p><p className="hint">{hit.sourceName}{hit.sourceType !== 0 ? ' · 此格式请在手机中阅读' : ''}</p><div className="actions"><button disabled={!online || busy} onClick={() => void action(hit, false)}>查看详情</button><button className="button-primary" disabled={!online || busy} onClick={() => void action(hit, true)}>加入书架</button></div></article>)}</div>
    {task && task.state !== 'running' && !task.results.length && <p>没有可用结果，可检查书源有效性后重试。</p>}
  </section>;
}
