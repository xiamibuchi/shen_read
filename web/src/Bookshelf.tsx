import { useEffect, useState } from 'react';
import { api, asPage, messageOf, authorizedFetch, coverPreviewResponse } from './api';
import { AuthorizedImage } from './AuthorizedImage';
import { MoreMenu } from './MoreMenu';
import type { Book, Group, Page } from './types';
import { usePageVisible } from './hooks';
import { readShelfCache, writeShelfCache, sameSnapshot } from './shelf-cache';

export function Bookshelf({ scope, online, onRead, onExport, refreshVersion = 0, active = true }: {
  scope?: string; active?: boolean;
  online: boolean; onRead: (book: Book) => void; onExport: (kind: string, book?: Book) => void; refreshVersion?: number;
}) {
  const visible = usePageVisible();
  const [query, setQuery] = useState(''); const [group, setGroup] = useState(''); const [page, setPage] = useState(0);
  const [snapshot, setSnapshot] = useState<{ key: string; data: Page<Book> }>();
  const [groups, setGroups] = useState<Group[]>(() => readShelfCache<Group[]>(scope, 'groups') || []); const [error, setError] = useState('');
  const [groupError, setGroupError] = useState('');
  const [busy, setBusy] = useState(false); const [revision, setRevision] = useState(0);
  const [coverBook, setCoverBook] = useState<Book>();
  const [sort, setSort] = useState('recent');
  const bookGroup = group || (query.trim() ? '' : '-1');
  const folders = groups.filter(item => item.id > 0);
  const currentGroup = groups.find(item => String(item.id) === group);
  const showFolders = !group && !query.trim();
  const cacheKey = JSON.stringify([query, bookGroup, sort, page]);
  const cached = readShelfCache<Page<Book>>(scope, cacheKey);
  const result = (snapshot?.key === cacheKey ? snapshot.data : cached) || { items: [], total: 0, page, pageSize: 30 };
  const hasSnapshot = snapshot?.key === cacheKey || !!cached;
  useEffect(() => {
    if (!online || !visible || !active) { setBusy(false); return; }
    const controller = new AbortController();
    api<Group[]>('library/groups', undefined, controller.signal).then(value => {
      if (controller.signal.aborted) return;
      setGroups(current => sameSnapshot(current, value) ? current : value);
      setGroupError('');
      writeShelfCache(scope, 'groups', value);
    }).catch(failure => { if (!controller.signal.aborted) setGroupError(`分组加载失败：${messageOf(failure)}`); });
    return () => controller.abort();
  }, [scope, online, visible, active, revision, refreshVersion]);
  useEffect(() => {
    if (!online || !visible || !active) { setBusy(false); return; }
    const controller = new AbortController();
    if (cached) setSnapshot(current => current?.key === cacheKey && sameSnapshot(current.data, cached) ? current : { key: cacheKey, data: cached });
    const timer = setTimeout(() => {
      if (!hasSnapshot) setBusy(true);
      setError('');
      const params = new URLSearchParams({ q: query, group: bookGroup, sort, page: String(page), pageSize: '30' });
      if (cached?.snapshotVersion) params.set('version', cached.snapshotVersion);
      api<Page<Book> | Book[]>(`library/books?${params}`, undefined, controller.signal)
        .then(value => {
          if (controller.signal.aborted) return;
          if (!Array.isArray(value) && value.unchanged) {
            if (!cached || !value.snapshotVersion || cached.snapshotVersion !== value.snapshotVersion) throw new Error('书架缓存已失效，请刷新重试。');
            return;
          }
          const data = asPage(value, page, 30);
          setSnapshot(current => current?.key === cacheKey && sameSnapshot(current.data, data) ? current : { key: cacheKey, data });
          writeShelfCache(scope, cacheKey, data);
        })
        .catch(failure => { if (!controller.signal.aborted) setError(messageOf(failure)); })
        .finally(() => { if (!controller.signal.aborted) setBusy(false); });
    }, 250);
    return () => { clearTimeout(timer); controller.abort(); };
  }, [scope, cacheKey, query, bookGroup, sort, page, online, visible, active, revision, refreshVersion]);
  function openFolder(id: string) { setGroup(id); setQuery(''); setPage(0); }
  async function remove(book: Book) {
    if (!confirm(`将“${book.name}”移出这台手机的书架？其他设备不受影响。`)) return;
    try { await api('library/book/remove', { ids: [book.id] }); setRevision(value => value + 1); }
    catch (failure) { setError(messageOf(failure)); }
  }
  return <section>
    <div className="section-heading"><div className="shelf-location">{group && <button className="shelf-back" onClick={() => openFolder('')}>返回书架</button>}<h2>{group ? currentGroup?.name || '分组' : '书架'}</h2></div><button disabled={!online || busy} onClick={() => setRevision(value => value + 1)}>刷新</button></div>
    <div className="filters shelf-filters"><label>搜索图书<input aria-label={group ? '搜索当前分组' : '搜索全书架'} value={query} onChange={event => { setQuery(event.target.value); setPage(0); }} /></label>
      <label>排序<select value={sort} onChange={event => { setSort(event.target.value); setPage(0); }}><option value="recent">最近阅读</option><option value="updated">最近更新</option><option value="name">书名</option><option value="author">作者</option></select></label></div>
    {error && <p role="alert" className="error">{error}</p>}
    {groupError && <p role="alert" className="error">{groupError}</p>}
    <div className="books">{showFolders && folders.map(folder => <button key={`group-${folder.id}`} className="shelf-folder" aria-label={`打开分组${folder.name}`} onClick={() => openFolder(String(folder.id))}>
      <span className="shelf-folder-cover" aria-hidden="true"><svg viewBox="0 0 64 64" fill="none" stroke="currentColor" strokeWidth="2"><path d="M6 20V14a4 4 0 0 1 4-4h16l7 8h21a4 4 0 0 1 4 4v28a4 4 0 0 1-4 4H10a4 4 0 0 1-4-4V20Z" /><path d="M6 24h52" /></svg></span><strong>{folder.name}</strong><small>分组文件夹</small>
    </button>)}{result.items.map(book => <div key={book.id} className="book-card">
      <button className="book-cover-open" aria-label={`阅读${book.name}`} disabled={!online || busy || book.readable === false} onClick={() => onRead(book)}>{book.cover ? <BookCover book={book} /> : <div className="book-cover default-cover" aria-label={`${book.name}默认封面`}><small>{book.origin.startsWith('loc_book') ? book.origin.replace('loc_book:', '').replace('loc_book', 'TXT').toUpperCase() : '图书'}</small><strong>{book.name}</strong></div>}</button>
      <button className="book-open" disabled={!online || busy || book.readable === false} onClick={() => onRead(book)}><strong>{book.name}</strong><span>{book.author || '作者未知'}</span><small>{book.origin.startsWith('loc_book') ? book.origin.replace('loc_book:', '').replace('loc_book', 'TXT').toUpperCase() : '网络书'}</small></button>
      <p className="hint">{book.progress || '尚未阅读'}{book.cacheSummary ? ` · ${book.cacheSummary}` : ''}</p>
      <MoreMenu label={`管理${book.name}`}>
        <button disabled={!online || busy || book.readable === false} onClick={() => onRead(book)}>继续阅读</button><button disabled={!online} onClick={() => setCoverBook(book)}>封面</button><button className="button-danger" disabled={!online} onClick={() => void remove(book)}>移出书架</button>
        <details><summary>导出</summary><div className="actions vertical"><button disabled={!online} onClick={() => onExport('BOOK', book)}>完整图书备份</button><button disabled={!online} onClick={() => onExport('READING_DATA', book)}>阅读数据</button><button disabled={!online} onClick={() => onExport('ORIGINAL', book)}>原件</button></div></details>
      </MoreMenu>
      {book.readable === false && <p className="hint">此格式暂不支持网页阅读，可在手机阅读或导出原件。</p>}
    </div>)}</div>
    {!result.items.length && !busy && hasSnapshot && !(showFolders && folders.length) && <p>{group && !query.trim() ? '此分组暂无图书。' : '当前筛选下没有图书。'}</p>}
    {coverBook && <CoverEditor book={coverBook} online={online} onClose={() => setCoverBook(undefined)} onSaved={() => { setCoverBook(undefined); setRevision(value => value + 1); }} />}
    <div className="pagination"><button disabled={page <= 0 || busy || !online} onClick={() => setPage(value => value - 1)}>上一页</button><span>第 {page + 1} 页 · {showFolders ? '未分组 ' : '共 '}{result.total} 本</span><button disabled={(page + 1) * 30 >= result.total || busy || !online} onClick={() => setPage(value => value + 1)}>下一页</button></div>
  </section>;
}

function BookCover({ book }: { book: Book }) {
  return <AuthorizedImage className="book-cover" alt={`${book.name}封面`} path={`library/book/cover?id=${encodeURIComponent(book.id)}&v=${encodeURIComponent(book.version || '')}`} />;
}

function CoverEditor({ book, online, onClose, onSaved }: { book: Book; online: boolean; onClose: () => void; onSaved: () => void }) {
  const [preview, setPreview] = useState<{ token: string; width: number; height: number }>();
  const [busy, setBusy] = useState(false); const [error, setError] = useState('');
  async function save(reset: boolean) {
    if (reset && !confirm('恢复此书的原始封面？当前自定义封面将被替换。')) return;
    setBusy(true); setError('');
    try { await api('library/book/cover/commit', { id: book.id, version: book.version, token: preview?.token, reset }); onSaved(); }
    catch (failure) { setError(messageOf(failure)); } finally { setBusy(false); }
  }
  return <div className="dialog-backdrop"><section role="dialog" aria-modal="true" aria-label="编辑图书封面" className="dialog"><h2>{book.name} · 封面</h2>
    <p className="hint">选择不超过 8 MiB、2400 万像素的位图。保存时沿用手机封面比例裁剪；手机同期修改后需重新载入。</p>
    <label>选择新封面<input type="file" accept="image/jpeg,image/png,image/webp,image/gif" disabled={!online || busy} onChange={async event => {
      const file = event.target.files?.[0]; if (!file) return;
      if (!file.size || file.size > 8 * 1024 * 1024) { setError('请选择大于 0 且不超过 8 MiB 的图片。'); return; }
      setBusy(true); setError(''); setPreview(undefined);
      try {
        const query = new URLSearchParams({ id: book.id, version: book.version || '' });
        const response = await authorizedFetch(`library/book/cover/preview?${query}`, { method: 'POST', headers: { 'Content-Type': 'application/octet-stream' }, body: file });
        const result = await coverPreviewResponse(response);
        setPreview(result);
      } catch (failure) { setError(messageOf(failure)); } finally { setBusy(false); }
    }} /></label>
    {preview && <><AuthorizedImage className="cover-preview" alt="新封面预览" lazy={false} path={`library/book/cover/preview?token=${encodeURIComponent(preview.token)}`} /><p>{preview.width} × {preview.height}</p></>}
    {error && <p role="alert" className="error">{error}</p>}
    <div className="actions"><button className="button-primary" disabled={!online || busy || !preview} onClick={() => void save(false)}>保存封面</button><button disabled={!online || busy} onClick={() => void save(true)}>恢复原封面</button><button disabled={busy} onClick={onClose}>取消</button></div>
  </section></div>;
}
