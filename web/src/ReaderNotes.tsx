import { useEffect, useRef, useState, type RefObject } from 'react';
import { api, messageOf } from './api';
import type { Chapter, EpubSelection, ReadingNote, ReadingNotes } from './types';
import { usePageVisible } from './hooks';

type SelectedText = { offset: number; endOffset: number; quote: string };
type Draft = { kind: ReadingNote['kind']; selected?: SelectedText; editing?: ReadingNote; note: string; colorIndex: number };

function selectedText(chapter: Chapter, root: HTMLElement | null, at: number): SelectedText {
  const selection = window.getSelection();
  if (!chapter.html && root && selection && !selection.isCollapsed && selection.rangeCount) {
    const range = selection.getRangeAt(0);
    function coordinate(node: Node, offset: number): number | undefined {
      const paragraph = (node instanceof Element ? node : node.parentElement)?.closest<HTMLElement>('[data-offset]');
      if (!paragraph || !root!.contains(paragraph)) return undefined;
      const prefix = document.createRange(); prefix.selectNodeContents(paragraph); prefix.setEnd(node, offset);
      return Number(paragraph.dataset.offset) + prefix.toString().length;
    }
    const start = coordinate(range.startContainer, range.startOffset); const end = coordinate(range.endContainer, range.endOffset);
    if (start !== undefined && end !== undefined && end > start) {
      if (end - start > 4000) throw new Error('选文最多 4000 字，请缩小范围。');
      return { offset: start, endOffset: end, quote: chapter.text.slice(start - chapter.windowStart, end - chapter.windowStart) };
    }
  }
  const local = Math.max(0, Math.min(chapter.text.length, at - chapter.windowStart));
  const start = chapter.text.lastIndexOf('\n', Math.max(0, local - 1)) + 1;
  const endAt = chapter.text.indexOf('\n', local); const end = endAt < 0 ? chapter.text.length : endAt;
  if (end - start > 4000) throw new Error('当前段落超过 4000 字，请在正文中选择较短的文字。');
  if (end <= start) throw new Error('当前段落为空，请先选择有文字的段落。');
  return { offset: chapter.windowStart + start, endOffset: chapter.windowStart + end, quote: chapter.text.slice(start, end) };
}

export function ReaderNotes({ chapter, offset, online, reader, onGo, refreshVersion = 0, epubSelection, selectionUnavailable, open }: {
  chapter: Chapter; offset: number; online: boolean; reader: RefObject<HTMLElement | null>;
  onGo: (chapter: number, offset: number) => void; refreshVersion?: number;
  epubSelection?: EpubSelection; selectionUnavailable?: boolean; open?: boolean;
}) {
  const visible = usePageVisible();
  const [expanded, setExpanded] = useState(false); const [snapshot, setSnapshot] = useState<ReadingNotes>();
  const [revision, setRevision] = useState(0); const [loading, setLoading] = useState(false); const [busy, setBusy] = useState(false);
  const [error, setError] = useState(''); const [notice, setNotice] = useState(''); const [draft, setDraft] = useState<Draft>();
  const generation = useRef(0); const mutation = useRef<AbortController | undefined>(undefined);
  useEffect(() => { ++generation.current; mutation.current?.abort(); setSnapshot(undefined); setDraft(undefined); setError(''); setNotice(''); setBusy(false); }, [chapter.book.id, chapter.index, chapter.revision]);
  useEffect(() => () => { ++generation.current; mutation.current?.abort(); }, []);
  useEffect(() => {
    if (!expanded || !online || !visible) { setLoading(false); return; }
    const controller = new AbortController(); setLoading(true); setError('');
    const params = new URLSearchParams({ id: chapter.book.id, chapter: String(chapter.index), revision: chapter.revision });
    api<ReadingNotes>(`library/notes?${params}`, undefined, controller.signal).then(value => {
      if (!controller.signal.aborted) setSnapshot(value);
    }).catch(failure => { if (!controller.signal.aborted) setError(messageOf(failure)); })
      .finally(() => { if (!controller.signal.aborted) setLoading(false); });
    return () => controller.abort();
  }, [expanded, online, visible, chapter.book.id, chapter.index, chapter.revision, revision, refreshVersion]);
  useEffect(() => { const visible = () => { if (!document.hidden) setRevision(value => value + 1); }; document.addEventListener('visibilitychange', visible); return () => document.removeEventListener('visibilitychange', visible); }, []);

  function begin(kind: ReadingNote['kind']) {
    try {
      if (kind === 'HIGHLIGHT' && selectionUnavailable) throw new Error('当前选文无法可靠对应原始文字锚点，请缩小范围后重选。');
      const selected = epubSelection || selectedText(chapter, reader.current, offset); setDraft({ kind, selected, note: '', colorIndex: 0 }); setError('');
    }
    catch (failure) { setError(messageOf(failure)); }
  }
  function identity() { return { bookId: chapter.book.id, chapter: chapter.index, revision: chapter.revision, bookVersion: snapshot!.bookVersion }; }
  async function mutate(path: string, payload: unknown, success: string) {
    const current = generation.current; const controller = new AbortController(); mutation.current = controller;
    setBusy(true); setError(''); setNotice('');
    try {
      await api(`library/notes/${path}`, payload, controller.signal);
      if (current !== generation.current) return;
      setDraft(undefined); setNotice(success); setRevision(value => value + 1);
    } catch (failure) { if (current === generation.current && !controller.signal.aborted) setError(messageOf(failure)); }
    finally { if (current === generation.current) setBusy(false); }
  }
  return <details className="reader-notes" open={open} onToggle={event => setExpanded(event.currentTarget.open)}>
    <summary>书签与批注</summary>
    <p className="hint">选中文字后新增批注；没有选文时使用当前段落。备注保存在手机，与手机书签、划线共用。修改冲突时保留草稿，可刷新列表后重新编辑。</p>
    {epubSelection && <p role="status">已选择 EPUB 原文 {epubSelection.endOffset - epubSelection.offset} 字，可添加批注。</p>}
    {selectionUnavailable && <p role="alert">选文暂时无法可靠定位，请缩小到同一段落后重选。</p>}
    <div className="actions"><button disabled={!online || busy || loading} onClick={() => setRevision(value => value + 1)}>刷新列表</button>
      <button disabled={!online || !snapshot || busy || loading} onMouseDown={event => event.preventDefault()} onClick={() => begin('BOOKMARK')}>在此添加书签</button>
      <button disabled={!online || !snapshot || busy || loading} onMouseDown={event => event.preventDefault()} onClick={() => begin('HIGHLIGHT')}>为选文添加批注</button></div>
    {loading && <p role="status">正在读取书签与批注…</p>}{error && <p role="alert" className="error">{error}</p>}{notice && <p role="status">{notice}</p>}
    {draft && <form className="panel" onSubmit={event => {
      event.preventDefault(); if (!snapshot || busy) return;
      if (draft.editing) void mutate('update', { ...identity(), id: draft.editing.id, kind: draft.kind, version: draft.editing.version, note: draft.note, colorIndex: draft.colorIndex }, '标记已更新。');
      else void mutate('create', { ...identity(), kind: draft.kind, ...draft.selected, note: draft.note, colorIndex: draft.colorIndex }, '标记已添加到手机。');
    }}><strong>{draft.editing ? '编辑' : '新增'}{draft.kind === 'BOOKMARK' ? '书签' : '批注'}</strong>
      <blockquote>{(draft.selected?.quote || draft.editing?.quote || '').slice(0, 240)}</blockquote>
      <label>备注<textarea maxLength={4000} value={draft.note} onChange={event => setDraft({ ...draft, note: event.target.value })} /></label>
      {draft.kind === 'HIGHLIGHT' && <label>标记色<select value={draft.colorIndex} onChange={event => setDraft({ ...draft, colorIndex: Number(event.target.value) })}>{[0, 1, 2, 3, 4].map(index => <option key={index} value={index}>第 {index + 1} 种标记色</option>)}</select></label>}
      <div className="actions"><button className="button-primary" disabled={!online || busy || !snapshot || loading}>保存</button><button type="button" disabled={busy} onClick={() => setDraft(undefined)}>取消编辑</button></div>
    </form>}
    <div className="list notes-list">{snapshot?.items.map(item => <div className="panel" key={`${item.kind}:${item.id}`}>
      <strong>{item.kind === 'BOOKMARK' ? '书签' : `划线 · 第 ${item.colorIndex + 1} 种标记色`} · {item.title || `第 ${item.chapter + 1} 章`}</strong>
      {item.quote && <p className="note-quote">{item.quote.slice(0, 240)}</p>}{item.note && <p className="note-content">{item.note}</p>}
      <div className="actions"><button disabled={!online || !item.jumpable || busy} onClick={() => onGo(item.chapter, item.offset)}>{item.exact ? '跳到标记位置' : '打开所在章节'}</button>
        <button disabled={!online || busy} onClick={() => setDraft({ kind: item.kind, editing: item, note: item.note || '', colorIndex: item.colorIndex })}>编辑备注</button>
        <button className="button-danger" disabled={!online || busy} onClick={() => { if (snapshot && confirm('删除此标记及备注？')) void mutate('delete', { ...identity(), id: item.id, kind: item.kind, version: item.version }, '标记已删除。'); }}>删除</button></div>
      {!item.jumpable && <small>此标记的原文锚点暂时无法验证，仍可编辑备注或删除。</small>}
    </div>)}</div>
    {snapshot && !snapshot.items.length && <p>这本书还没有书签或批注。</p>}{snapshot?.limited && <p className="hint">本次仅显示前 500 条标记。</p>}
  </details>;
}
