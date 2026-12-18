import { useEffect, useRef, useState } from 'react';
import { sha256 } from '@noble/hashes/sha2.js';
import { api, messageOf, textOf, authorizedFetch, responseError } from './api';
import { useVisibleTask } from './hooks';
import { uploadKind } from './transfer-kind';
import type { Book, Transfer, TransferManifest } from './types';

const chunkBytes = 1024 * 1024;
type TransferLimits = { chunkBytes: number; transferBytes: number; stagingBytes: number };
const protocolLimits: TransferLimits = { chunkBytes, transferBytes: 2 * 1024 ** 3, stagingBytes: 4 * 1024 ** 3 };
const labels: Record<string, string> = { WAITING_APPROVAL: '等待手机允许接收', PREPARING: '准备中', PAUSED: '已暂停，开启手机服务后继续', READY: '可下载', DELIVERED: '已送达，等待对方确认', RECEIVING: '接收中', VERIFIED: '校验完成', PREVIEW: '等待确认导入', COMMITTING: '导入中', COMPLETED: '已导入', CANCELLED: '已取消', FAILED: '失败', NEEDS_REVIEW: '需要重新预览' };
const decisions: Record<string, string> = { ADD_NEW: '添加图书', MERGE_NOTES: '合并书签与批注，保留手机进度', REPLACE_READING_DATA: '采用备份中的阅读位置和标注', KEEP_SOURCES: '只添加缺少的书源，保留同地址规则', UPDATE_SOURCES: '覆盖同地址书源', RESTORE_SHELF: '恢复书架备份' };
export type ExportRequest = { kind: string; book?: Book; nonce: number };
function uuid() {
  const value = crypto.getRandomValues(new Uint8Array(16)); value[6] = (value[6] & 15) | 64; value[8] = (value[8] & 63) | 128;
  const hex = [...value].map(byte => byte.toString(16).padStart(2, '0')).join('');
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}
const digestHex = (value: Uint8Array) => [...value].map(byte => byte.toString(16).padStart(2, '0')).join('');
function size(value: number) { return value >= 1024 * 1024 ? `${(value / 1024 / 1024).toFixed(1)} MiB` : `${value || 0} B`; }
function limitSize(value: number) { return value >= 1024 ** 3 ? `${value / 1024 ** 3} GiB` : size(value); }

export function Transfers({ online, exporting, onExportConsumed }: { online: boolean; exporting?: ExportRequest; onExportConsumed: () => void }) {
  const [items, setItems] = useState<Transfer[]>([]); const [active, setActive] = useState<Transfer>();
  const [error, setError] = useState(''); const [message, setMessage] = useState(''); const [busy, setBusy] = useState(false);
  const [kind, setKind] = useState('ORIGINAL'); const [decision, setDecision] = useState('');
  const [revision, setRevision] = useState(0); const [allowPartial, setAllowPartial] = useState(false);
  const [exportDraft, setExportDraft] = useState<ExportRequest>();
  const [limits, setLimits] = useState<TransferLimits>(protocolLimits); const [limitsLoaded, setLimitsLoaded] = useState(false); const [limitsFailed, setLimitsFailed] = useState(false);
  const [dragging, setDragging] = useState(false); const dragDepth = useRef(0);
  const cancellation = useRef<AbortController | undefined>(undefined); const exportHandled = useRef<number | undefined>(undefined);
  const activeUpdates = useVisibleTask<Transfer>(active?.id ? `transfers/${encodeURIComponent(active.id)}` : undefined,
    online && !busy && !!active && ['WAITING_APPROVAL', 'PREPARING', 'PAUSED', 'RECEIVING', 'COMMITTING'].includes(active.state));
  useEffect(() => {
    if (!online) return;
    const controller = new AbortController(); setLimitsLoaded(false); setLimitsFailed(false); setLimits(protocolLimits);
    api<{ limits?: Partial<TransferLimits> }>('capabilities', undefined, controller.signal).then(value => {
      const next = value.limits;
      if (controller.signal.aborted) return;
      if (!next || !Object.values({ chunkBytes: next.chunkBytes, transferBytes: next.transferBytes, stagingBytes: next.stagingBytes }).every(item => Number.isSafeInteger(item) && item! > 0)) { setLimitsFailed(true); return; }
      setLimits({ chunkBytes: next.chunkBytes!, transferBytes: next.transferBytes!, stagingBytes: next.stagingBytes! }); setLimitsLoaded(true);
    }).catch(() => { if (!controller.signal.aborted) setLimitsFailed(true); });
    return () => controller.abort();
  }, [online, revision]);
  useEffect(() => { if (activeUpdates.task) setActive(current => current?.id === activeUpdates.task!.id ? activeUpdates.task : current); }, [activeUpdates.task]);
  useEffect(() => {
    if (!online) return;
    let disposed = false; let timer: ReturnType<typeof setTimeout>; let controller: AbortController;
    async function refresh() {
      if (disposed || document.hidden) return;
      clearTimeout(timer); controller?.abort(); const current = new AbortController(); controller = current;
      try { const result = await api<Transfer[]>('transfers', undefined, current.signal); if (!disposed && !current.signal.aborted && controller === current) setItems(result); }
      catch (failure) { if (!disposed && !current.signal.aborted && controller === current) setError(messageOf(failure)); }
      if (!disposed && !current.signal.aborted && controller === current) timer = setTimeout(refresh, 5000);
    }
    const visible = () => { clearTimeout(timer); if (!document.hidden) void refresh(); else controller?.abort(); };
    void refresh(); document.addEventListener('visibilitychange', visible);
    return () => { disposed = true; clearTimeout(timer); controller?.abort(); document.removeEventListener('visibilitychange', visible); };
  }, [online, revision]);
  useEffect(() => {
    if (!exporting || exportHandled.current === exporting.nonce) return;
    exportHandled.current = exporting.nonce; setExportDraft(exporting); setAllowPartial(false); onExportConsumed();
  }, [exporting, onExportConsumed]);
  useEffect(() => () => cancellation.current?.abort(), []);

  function show(task: Transfer) {
    setActive(task); setDecision(task.preview?.decisions.find(item => !['REPLACE_READING_DATA', 'UPDATE_SOURCES'].includes(item)) || task.preview?.decisions[0] || '');
  }
  function clearResume(manifest?: TransferManifest) {
    if (!manifest) return;
    try { localStorage.removeItem(`shenread-upload:${manifest.sha256}:${manifest.bytes}:${manifest.kind}:${manifest.fileName}`); } catch { /* optional browser resume shortcut */ }
  }
  async function refreshTask(id: string) { const value = await api<Transfer>(`transfers/${encodeURIComponent(id)}`); show(value); setRevision(current => current + 1); return value; }
  async function action(task: Transfer, operation: string) {
    setBusy(true); setError('');
    try {
      const result = await api<Transfer>(`transfers/${encodeURIComponent(task.id)}/${operation}`, {});
      show(result); if (operation === 'cancel') clearResume(result.manifest || task.manifest); setRevision(value => value + 1);
    } catch (failure) { setError(messageOf(failure)); } finally { setBusy(false); }
  }
  async function upload(file: File) {
    if (!online || busy) return;
    if (!file.size || file.size > limits.transferBytes) { setError(`请选择大于 0 且不超过 ${limitSize(limits.transferBytes)} 的文件。`); return; }
    const chunkBytes = limits.chunkBytes;
    setBusy(true); setError(''); setActive(undefined); const controller = new AbortController(); cancellation.current = controller;
    try {
      const selectedKind = uploadKind(file.name, kind);
      const digest = sha256.create(); const chunkHashes: string[] = [];
      for (let start = 0; start < file.size; start += chunkBytes) {
        if (controller.signal.aborted) throw new Error('已暂停，可重新选择相同文件继续。');
        const bytes = new Uint8Array(await file.slice(start, start + chunkBytes).arrayBuffer()); digest.update(bytes); chunkHashes.push(digestHex(sha256(bytes)));
        if (!document.hidden) setMessage(`正在校验文件：${Math.min(100, Math.round((start + bytes.length) / file.size * 100))}%`);
      }
      const hash = digestHex(digest.digest()); const key = `shenread-upload:${hash}:${file.size}:${selectedKind}:${file.name}`;
      let id = uuid(); try { id = localStorage.getItem(key) || id; localStorage.setItem(key, id); } catch { /* File selection still works without optional browser resume shortcut. */ }
      const manifest: TransferManifest = { version: 1, id, fileName: file.name, title: file.name, kind: selectedKind, bytes: file.size, sha256: hash, chunkBytes, chunkHashes, cachedChapters: 0, totalChapters: 0 };
      let task = await api<Transfer>('transfers/receive', { manifest }, controller.signal); show(task);
      if (task.state === 'COMPLETED') { clearResume(task.manifest); setMessage('相同任务已完成，未重复导入。'); return; }
      for (const index of task.missingChunks) {
        if (controller.signal.aborted) throw new Error('已暂停，可重新选择相同文件继续。');
        if (!document.hidden) setMessage(`正在上传：第 ${index + 1} / ${chunkHashes.length} 块`);
        const response = await authorizedFetch(`transfers/${encodeURIComponent(task.id)}/chunks/${index}`, { method: 'PUT', body: file.slice(index * chunkBytes, Math.min(file.size, (index + 1) * chunkBytes)), headers: { 'Content-Type': 'application/octet-stream' }, signal: controller.signal });
        if (!response.ok) { const result = await responseError(response); throw new Error(result || `上传失败（${response.status}），重新选择同一文件可继续。`); }
      }
      task = await api<Transfer>(`transfers/${encodeURIComponent(task.id)}/verify`, {}, controller.signal);
      show(task); setMessage('上传与校验完成，请生成预览并确认导入。'); setRevision(value => value + 1);
    } catch (failure) { setMessage(''); setError(controller.signal.aborted ? '已暂停；重新选择相同文件可继续上传缺失分块。' : messageOf(failure)); }
    finally { setBusy(false); cancellation.current = undefined; }
  }
  return <section>
    <div className="section-heading"><h2>传输与导入</h2><div className="actions"><button disabled={!online || busy} onClick={() => { setAllowPartial(false); setExportDraft({ kind: 'SOURCES', nonce: 0 }); }}>导出书源备份</button><button disabled={!online || busy} onClick={() => { setAllowPartial(false); setExportDraft({ kind: 'SHELF', nonce: 0 }); }}>导出全书架备份</button><button disabled={!online} onClick={() => setRevision(value => value + 1)}>刷新</button></div></div>
    <p className="hint">上传文件先校验并生成预览，确认后才导入手机。传输中断可重新选择相同文件继续，手机须保持局域网服务开启。</p>
    <p className="hint">{limitsLoaded ? '手机当前限额' : limitsFailed ? '能力查询暂不可用，显示协议默认限额，可点击刷新重试' : '协议默认限额（能力查询尚未完成）'}：单文件 {limitSize(limits.transferBytes)}，手机总暂存 {limitSize(limits.stagingBytes)}，分块 {limitSize(limits.chunkBytes)}。实际可用空间由手机在接收时检查。</p>
    {exportDraft && <section className="panel"><h3>导出{exportDraft.book?.name || (exportDraft.kind === 'SHELF' ? '全书架备份' : '书源备份')}</h3>
      {exportDraft.kind === 'SHELF' && <p className="hint">包含书架整理信息和本地图书；网络书不包含正文。</p>}
      {exportDraft.book && <p role="status">缓存情况：{exportDraft.book.cacheSummary || '当前列表未提供缓存摘要，生成备份时由手机再次核对'}。导出只包含已有原件、缓存或阅读数据，不会自动下载缺少章节。</p>}
      {exportDraft.kind === 'BOOK' && <label className="check-label"><input type="checkbox" checked={allowPartial} onChange={event => setAllowPartial(event.target.checked)} />允许不完整的网络书缓存（不会自动下载缺失章节）</label>}
      <div className="actions"><button className="button-primary" disabled={!online || busy} onClick={async () => { setBusy(true); setError(''); try { show(await api<Transfer>('transfers/exports', { kind: exportDraft.kind, bookId: exportDraft.book?.id, allowPartial })); setExportDraft(undefined); setRevision(value => value + 1); } catch (failure) { setError(messageOf(failure)); } finally { setBusy(false); } }}>生成备份</button><button onClick={() => setExportDraft(undefined)}>取消导出</button></div>
    </section>}
    <div className="panel" role="region" aria-label="图书与书源文件上传区" onDragEnter={event => {
      if (!event.dataTransfer.types.includes('Files')) return; event.preventDefault(); dragDepth.current++; setDragging(true);
    }} onDragOver={event => { if (!event.dataTransfer.types.includes('Files')) return; event.preventDefault(); event.dataTransfer.dropEffect = online && !busy ? 'copy' : 'none'; }} onDragLeave={event => {
      event.preventDefault(); dragDepth.current = Math.max(0, dragDepth.current - 1); if (!dragDepth.current) setDragging(false);
    }} onDrop={event => {
      event.preventDefault(); dragDepth.current = 0; setDragging(false);
      if (!online || busy) { setError('请先连接手机，并等待当前任务结束后再拖入文件。'); return; }
      if (event.dataTransfer.files.length !== 1) { setError('每次拖入一个文件；多个文件请逐个上传。'); return; }
      const file = event.dataTransfer.files[0]; if (file) void upload(file);
    }}><p role="status">{dragging ? '松开以校验并上传这个文件' : '将文件拖到此处，或使用下方“选择文件”。导入书架备份时请先选择全书架备份类型。'}</p>
      <label>归档类型<select value={kind} onChange={event => setKind(event.target.value)} disabled={busy}><option value="ORIGINAL">图书原件／自动识别归档</option><option value="BOOK">完整图书备份 .lgrb</option><option value="READING_DATA">阅读数据备份 .lgrb</option><option value="SOURCES">书源备份 .lgsb</option><option value="SHELF">全书架备份 .zip</option></select></label>
      <label>选择文件或重新选择原文件继续<input type="file" disabled={!online || busy} onChange={event => { const file = event.target.files?.[0]; if (file) void upload(file); event.target.value = ''; }} /></label>
      {busy && <button onClick={() => cancellation.current?.abort()}>暂停上传</button>}
    </div>
    {message && <p role="status">{message}</p>}{error && <p role="alert" className="error">{error}</p>}
    {activeUpdates.error && <p role="alert" className="error">{activeUpdates.error}</p>}
    <div className="list">{items.map(task => <button className="transfer-row" key={task.id} disabled={!online} onClick={() => void refreshTask(task.id).catch(failure => setError(messageOf(failure)))}><strong>{task.title || task.fileName}</strong><span>{labels[task.state] || task.state} · {size(task.receivedBytes)} / {size(task.bytes)}</span></button>)}</div>
    {!items.length && <p>暂无传输记录。可从书架导出图书，或选择文件上传。</p>}
    {active && <section className="panel"><h3>{active.title || active.fileName}</h3><p>{labels[active.state] || active.state} · {size(active.receivedBytes)} / {size(active.bytes)}</p>
      {active.error && <p role="alert" className="error">{active.error}</p>}
      {active.direction === 'EXPORT' && active.state === 'READY' && <button disabled={!online || busy} onClick={async () => {
        setBusy(true); setError('');
        try {
          await api('library/session');
          const link = document.createElement('a'); link.href = `/api/v1/transfers/${encodeURIComponent(active.id)}/download`; link.download = active.fileName;
          document.body.appendChild(link); link.click(); link.remove(); setMessage('已请求浏览器下载文件，可在浏览器下载列表查看。');
        } catch (failure) { setError(messageOf(failure)); } finally { setBusy(false); }
      }}>下载文件</button>}
      {active.manifest && active.manifest.totalChapters > 0 && <p>缓存章节：{active.manifest.cachedChapters} / {active.manifest.totalChapters}</p>}
      {active.direction === 'IMPORT' && ['VERIFIED', 'NEEDS_REVIEW'].includes(active.state) && <button className="button-primary" disabled={!online || busy} onClick={() => void action(active, 'preview')}>生成导入预览</button>}
      {active.preview && active.state === 'PREVIEW' && <><h4>导入预览</h4><p>{active.preview.title}{active.preview.author ? ` · ${active.preview.author}` : ''}</p>{active.kind === 'SHELF' ? <p>备份包含 {active.preview.count ?? 0} 本图书，将按手机的书架恢复规则合并。</p> : <p>现有图书：{active.preview.existing ? '是' : '否'} · 新增 {active.preview.added} · 有变化 {active.preview.changed} · 书签 {active.preview.bookmarks} · 批注 {active.preview.highlights}</p>}<label>恢复方式<select value={decision} onChange={event => setDecision(event.target.value)}>{active.preview.decisions.map(item => <option key={item} value={item}>{decisions[item] || item}</option>)}</select></label>
        <button className="button-primary" disabled={!online || busy || !decision} onClick={async () => {
          if (['REPLACE_READING_DATA', 'UPDATE_SOURCES'].includes(decision) && !confirm('此操作会采用备份中的阅读数据或覆盖同地址书源，确认继续？')) return;
          setBusy(true); setError(''); try { const result = await api<Transfer>(`transfers/${encodeURIComponent(active.id)}/commit`, { previewId: active.preview!.id, decision }); show(result); if (result.state === 'COMPLETED') clearResume(result.manifest || active.manifest); setRevision(value => value + 1); setMessage(result.state === 'COMPLETED' ? '导入已完成。' : '已提交导入，请查看任务状态。'); } catch (failure) { setError(messageOf(failure)); } finally { setBusy(false); }
        }}>确认导入</button></>}
      {active.receipt !== undefined && <details><summary>查看完成回执</summary><pre className="result">{textOf(active.receipt)}</pre></details>}
      <div className="actions"><button disabled={!online || busy} onClick={() => void refreshTask(active.id).catch(failure => setError(messageOf(failure)))}>刷新状态</button><button disabled={!online || busy || ['COMPLETED', 'CANCELLED'].includes(active.state)} onClick={() => void action(active, 'cancel')}>取消任务</button><button onClick={() => setActive(undefined)}>收起</button></div>
    </section>}
  </section>;
}
