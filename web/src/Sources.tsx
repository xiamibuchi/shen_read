import { useEffect, useState } from 'react';
import { api, asPage, downloadText, messageOf, textOf } from './api';
import { usePageVisible, useVisibleTask } from './hooks';
import type { Page, Source, SourceDetail, Task } from './types';

const stages = ['SEARCH', 'EXPLORE', 'INFO', 'TOC', 'CONTENT'];
const stageNames: Record<string, string> = { SEARCH: '搜索', EXPLORE: '发现', INFO: '详情', TOC: '目录', CONTENT: '正文', RULE: '自定义规则' };
export function Sources({ online, refreshVersion = 0 }: { online: boolean; refreshVersion?: number }) {
  const visible = usePageVisible();
  const [query, setQuery] = useState(''); const [page, setPage] = useState(0); const [revision, setRevision] = useState(0);
  const [sources, setSources] = useState<Page<Source>>({ items: [], total: 0, page: 0, pageSize: 30 });
  const [selected, setSelected] = useState<string[]>([]); const [error, setError] = useState(''); const [busy, setBusy] = useState(false);
  const [editor, setEditor] = useState<SourceDetail>(); const [importing, setImporting] = useState(false); const [tools, setTools] = useState<'check' | 'debug'>();
  const [history, setHistory] = useState<{ name: string; text: string }>();
  const [taskId, setTaskId] = useState<string>(() => { try { return sessionStorage.getItem('shenread-source-task') || ''; } catch { return ''; } });
  const task = useVisibleTask<Task>(taskId ? `sources/tasks?id=${encodeURIComponent(taskId)}` : undefined, online);
  useEffect(() => {
    if (!online || !visible) { setBusy(false); return; }
    const controller = new AbortController();
    const timer = setTimeout(() => {
      setBusy(true); setError('');
      const params = new URLSearchParams({ q: query, page: String(page), pageSize: '30' });
      api<Page<Source> | Source[]>(`sources?${params}`, undefined, controller.signal)
        .then(value => setSources(asPage(value, page, 30)))
        .catch(failure => { if (!controller.signal.aborted) setError(messageOf(failure)); })
        .finally(() => { if (!controller.signal.aborted) setBusy(false); });
    }, 250);
    return () => { clearTimeout(timer); controller.abort(); };
  }, [online, visible, query, page, revision, refreshVersion]);
  function rememberTask(id: string) { setTaskId(id); try { sessionStorage.setItem('shenread-source-task', id); } catch { /* optional task shortcut */ } }
  async function batch(action: string, group?: string) {
    if (!selected.length) return;
    if (action === 'delete' && !confirm(`删除选中的 ${selected.length} 个书源？已加入的图书仍保留。`)) return;
    setBusy(true); setError('');
    try { await api('sources/batch', { urls: selected, action, group }); setSelected([]); setRevision(value => value + 1); }
    catch (failure) { setError(messageOf(failure)); } finally { setBusy(false); }
  }
  return <section>
    <div className="section-heading"><h2>书源管理</h2><button disabled={!online || busy} onClick={() => setRevision(value => value + 1)}>刷新</button></div>
    <label>搜索书源<input value={query} onChange={event => { setQuery(event.target.value); setPage(0); }} /></label>
    <div className="actions"><button className="button-primary" disabled={!online} onClick={() => setImporting(true)}>导入书源</button><button disabled={!online || busy} onClick={async () => {
      setError(''); try { const result = await api<{ json: string }>('sources/export', { urls: selected.length ? selected : undefined }); downloadText('神羊阅读书源.json', result.json); } catch (failure) { setError(messageOf(failure)); }
    }}>{selected.length ? '导出选中' : '导出全部'}</button></div>
    <p className="hint">书源规则和自定义请求头可能包含站点凭据，请妥善保存导出文件。</p>
    <div className="selection-bar"><span>已选 {selected.length} 个</span><button onClick={() => setSelected(current => [...new Set([...current, ...sources.items.map(source => source.url)])])}>选择本页</button><button onClick={() => setSelected([])}>清空选择</button>
      <button disabled={!selected.length || !online || busy} onClick={() => void batch('enable')}>启用</button><button disabled={!selected.length || !online || busy} onClick={() => void batch('disable')}>停用</button>
      <button disabled={!selected.length || !online || busy} onClick={() => { const name = prompt('分组名称（留空可移除分组）'); if (name !== null) void batch('group', name); }}>分组</button>
      <button className="button-danger" disabled={!selected.length || !online || busy} onClick={() => void batch('delete')}>删除</button><button disabled={!selected.length || !online} onClick={() => setTools('check')}>检查选中书源</button>
      <button disabled={selected.length !== 1 || !online} onClick={() => setTools('debug')}>规则调试</button>
    </div>
    {error && <p role="alert" className="error">{error}</p>}
    <div className="list">{sources.items.map(source => <div key={source.url} className="source-row">
      <label className="check-label"><input type="checkbox" checked={selected.includes(source.url)} onChange={event => setSelected(current => event.target.checked ? [...current, source.url] : current.filter(url => url !== source.url))} /><span><strong>{source.name}</strong><small>{source.group || '未分组'} · {source.enabled ? '已启用' : '已停用'}</small><small className="break-anywhere">{source.url}</small></span></label>
      <div className="actions"><button disabled={!online} onClick={async () => {
        try { setEditor(await api<SourceDetail>(`sources/detail?url=${encodeURIComponent(source.url)}`)); } catch (failure) { setError(messageOf(failure)); }
      }}>编辑规则</button><button disabled={!online} onClick={() => { setSelected([source.url]); setTools('check'); }}>有效性检查</button><button disabled={!online} onClick={async () => {
        try { const result = await api<{ history: string }>(`sources/history?url=${encodeURIComponent(source.url)}`); setHistory({ name: source.name, text: result.history }); } catch (failure) { setError(messageOf(failure)); }
      }}>检查历史</button></div>
    </div>)}</div>
    {!sources.items.length && !busy && <p>当前筛选下没有书源。</p>}
    <div className="pagination"><button disabled={page <= 0 || !online || busy} onClick={() => setPage(value => value - 1)}>上一页</button><span>第 {page + 1} 页 · 共 {sources.total} 个</span><button disabled={(page + 1) * 30 >= sources.total || !online || busy} onClick={() => setPage(value => value + 1)}>下一页</button></div>
    {taskId && <section className="panel"><div className="section-heading"><h3>检查／调试任务</h3><button onClick={task.retry}>刷新任务</button></div><p>{({ running: '运行中', completed: '已完成', failed: '失败', cancelled: '已停止' } as Record<string, string>)[task.task?.state || ''] || '正在读取任务'} {task.task?.progress}</p>
      {(task.error || task.task?.error) && <p role="alert" className="error">{task.error || task.task?.error}</p>}
      {task.task?.result !== undefined && <DiagnosticsResult result={task.task.result} onRetry={urls => { setSelected(urls); setTools('check'); }} />}
      <button disabled={!online} onClick={async () => { try { await api('sources/tasks/cancel', { id: taskId }); task.retry(); } catch (failure) { setError(messageOf(failure)); } }}>停止任务</button>
    </section>}
    {editor && <SourceEditor detail={editor} online={online} onClose={() => setEditor(undefined)} onSaved={() => { setEditor(undefined); setRevision(value => value + 1); }} />}
    {importing && <SourceImport online={online} onClose={() => setImporting(false)} onImported={() => { setImporting(false); setRevision(value => value + 1); }} />}
    {tools && <SourceTools mode={tools} urls={selected} online={online} onClose={() => setTools(undefined)} onStarted={id => { rememberTask(id); setTools(undefined); }} />}
    {history && <div className="dialog-backdrop"><section role="dialog" aria-modal="true" aria-label="书源检查历史" className="dialog"><h2>{history.name} · 最近检查</h2><pre className="result">{history.text || '尚无已保存的检查记录。'}</pre><button onClick={() => setHistory(undefined)}>关闭</button></section></div>}
  </section>;
}

function SourceEditor({ detail, online, onClose, onSaved }: { detail: SourceDetail; online: boolean; onClose: () => void; onSaved: () => void }) {
  const [json, setJson] = useState(detail.json); const [error, setError] = useState(''); const [saving, setSaving] = useState(false);
  return <div className="dialog-backdrop"><section role="dialog" aria-modal="true" aria-labelledby="source-edit-title" className="dialog wide"><h2 id="source-edit-title">编辑书源规则</h2><p className="hint">地址保持不变，保留未知字段。手机同期编辑过时会拒绝覆盖，请重新载入后合并。</p><label>完整 JSON<textarea className="code-editor" rows={18} value={json} spellCheck={false} onChange={event => setJson(event.target.value)} /></label>
    {error && <p role="alert" className="error">{error}</p>}<div className="actions"><button className="button-primary" disabled={!online || saving} onClick={async () => { setSaving(true); setError('');
      try { JSON.parse(json); await api('sources/save', { url: detail.url, json, version: detail.version }); onSaved(); } catch (failure) { setError(messageOf(failure)); } finally { setSaving(false); }
    }}>保存规则</button><button onClick={onClose}>取消</button></div></section></div>;
}

function SourceImport({ online, onClose, onImported }: { online: boolean; onClose: () => void; onImported: () => void }) {
  const [json, setJson] = useState(''); const [preview, setPreview] = useState<{ id: string; summary: unknown; details?: unknown }>();
  const [overwrite, setOverwrite] = useState(false); const [error, setError] = useState(''); const [busy, setBusy] = useState(false);
  return <div className="dialog-backdrop"><section role="dialog" aria-modal="true" aria-labelledby="source-import-title" className="dialog wide"><h2 id="source-import-title">导入书源</h2>
    {!preview ? <><label>选择 JSON 文件<input type="file" accept=".json,application/json" onChange={async event => { const file = event.target.files?.[0]; if (!file) return; if (file.size > 8 * 1024 * 1024) { setError('书源文件超过 8 MiB，请拆分后导入。'); return; } setJson(await file.text()); }} /></label><label>或粘贴书源 JSON<textarea className="code-editor" rows={12} value={json} spellCheck={false} onChange={event => setJson(event.target.value)} /></label></>
      : <><h3>导入预览</h3><pre className="result">{textOf(preview.summary)}{preview.details ? '\n' + textOf(preview.details) : ''}</pre><label className="check-label"><input type="checkbox" checked={overwrite} onChange={event => setOverwrite(event.target.checked)} />覆盖同地址书源（默认保留手机上的规则）</label></>}
    {error && <p role="alert" className="error">{error}</p>}<div className="actions"><button className="button-primary" disabled={!online || busy || (!preview && !json.trim())} onClick={async () => { setBusy(true); setError('');
      try { if (!preview) { JSON.parse(json); setPreview(await api('sources/import/preview', { json })); } else { await api('sources/import/commit', { id: preview.id, overwrite }); onImported(); } } catch (failure) { setError(messageOf(failure)); } finally { setBusy(false); }
    }}>{preview ? '确认导入' : '生成预览'}</button>{preview && <button onClick={() => { setPreview(undefined); setOverwrite(false); }}>重新预览</button>}<button onClick={onClose}>取消</button></div></section></div>;
}

function SourceTools({ mode, urls, online, onClose, onStarted }: { mode: 'check' | 'debug'; urls: string[]; online: boolean; onClose: () => void; onStarted: (id: string) => void }) {
  const [keyword, setKeyword] = useState('斗破苍穹'); const [timeout, setTimeout] = useState(20); const [checked, setChecked] = useState(['SEARCH', 'INFO', 'TOC', 'CONTENT']);
  const [bookUrl, setBookUrl] = useState('');
  const [stage, setStage] = useState('SEARCH'); const [input, setInput] = useState(''); const [rule, setRule] = useState(''); const [payload, setPayload] = useState(''); const [error, setError] = useState(''); const [busy, setBusy] = useState(false);
  return <div className="dialog-backdrop"><section role="dialog" aria-modal="true" aria-labelledby="source-tools-title" className="dialog"><h2 id="source-tools-title">{mode === 'check' ? `检查 ${urls.length} 个书源` : '规则调试'}</h2>
    {mode === 'check' ? <><label>搜索关键词<input value={keyword} onChange={event => setKeyword(event.target.value)} /></label><label>书籍地址（跳过搜索时填写）<input value={bookUrl} onChange={event => setBookUrl(event.target.value)} /></label><div className="actions">{stages.map(item => <label className="check-label" key={item}><input type="checkbox" checked={checked.includes(item)} onChange={event => setChecked(current => event.target.checked ? [...current, item] : current.filter(value => value !== item))} />{stageNames[item]}</label>)}</div><p className="hint">检查会请求实际网站，不加入书架；一次失败不代表永久失效，可更换关键词重试。正文检查需同时选择目录。</p></>
      : <><label>阶段<select value={stage} onChange={event => setStage(event.target.value)}>{[...stages, 'RULE'].map(item => <option key={item} value={item}>{stageNames[item]}</option>)}</select></label><label>{stage === 'SEARCH' ? '搜索关键词' : '请求地址'}<input value={input} onChange={event => setInput(event.target.value)} /></label>{stage === 'RULE' && <><label>规则<textarea value={rule} onChange={event => setRule(event.target.value)} rows={4} /></label><label>测试 HTML／JSON（可选）<textarea value={payload} onChange={event => setPayload(event.target.value)} rows={6} /></label></>}</>}
    <label>每阶段超时（秒）<input type="number" min={1} max={120} value={timeout} onChange={event => setTimeout(Number(event.target.value))} /></label>
    {error && <p role="alert" className="error">{error}</p>}<div className="actions"><button className="button-primary" disabled={!online || busy || (mode === 'check' && !checked.length)} onClick={async () => { setBusy(true); setError('');
      try { const request = mode === 'check' ? { urls, keyword, bookUrl, timeoutSeconds: timeout, stages: checked } : { url: urls[0], stage, input, rule, payload, timeout }; const result = await api<{ id: string }>(`sources/${mode}`, request); onStarted(result.id); } catch (failure) { setError(messageOf(failure)); } finally { setBusy(false); }
    }}>开始{mode === 'check' ? '检查' : '调试'}</button><button onClick={onClose}>取消</button></div></section></div>;
}

function DiagnosticsResult({ result, onRetry }: { result: unknown; onRetry: (urls: string[]) => void }) {
  const [onlyFailed, setOnlyFailed] = useState(false);
  if (!result || typeof result !== 'object') return <pre className="result">{textOf(result)}</pre>;
  const value = result as Record<string, unknown>;
  if (Array.isArray(value.checks)) {
    const checks = value.checks as { url: string; name: string; checkedAt: number; results: { stage: string; status: string; detail: string; elapsedMs: number; failureKind?: string }[] }[];
    const visible = checks.filter(check => !onlyFailed || check.results.some(stage => stage.status === '失败'));
    return <><label className="check-label"><input type="checkbox" checked={onlyFailed} onChange={event => setOnlyFailed(event.target.checked)} />仅显示失败书源</label><p>{checks.length} 个书源已完成检查{onlyFailed ? `，其中 ${visible.length} 个有失败阶段` : ''}</p><button disabled={!checks.some(check => check.results.some(stage => stage.status === '失败'))} onClick={() => onRetry(checks.filter(check => check.results.some(stage => stage.status === '失败')).map(check => check.url))}>重试失败书源</button>
      {visible.map(check => <details key={check.url}><summary>{check.name} · {check.results.some(stage => stage.status === '失败') ? '有失败阶段' : '已通过所选阶段'}</summary><p className="hint">{new Date(check.checkedAt).toLocaleString()}</p>{check.results.map((stage, index) => <div key={index}><strong>{stageNames[stage.stage] || stage.stage} · {stage.status} · {stage.elapsedMs} ms</strong><pre className="result">{stage.detail}</pre></div>)}</details>)}
    </>;
  }
  if ('output' in value || 'logs' in value || 'response' in value) return <>
    <details open><summary>规则输出</summary><pre className="result">{textOf(value.output)}</pre></details>
    <details><summary>请求与脚本日志</summary><pre className="result">{Array.isArray(value.logs) ? value.logs.join('\n') : textOf(value.logs)}</pre></details>
    <details><summary>响应原文</summary><pre className="result">{textOf(value.response)}</pre></details>
  </>;
  return <pre className="result">{textOf(result)}</pre>;
}
