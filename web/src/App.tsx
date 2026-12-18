import { useCallback, useRef, useState } from 'react';
import { api, messageOf } from './api';
import { useSession } from './hooks';
import { Pairing } from './Pairing';
import { Bookshelf } from './Bookshelf';
import { Sources } from './Sources';
import { Reader } from './Reader';
import { FixedPageReader } from './FixedPageReader';
import { Transfers, type ExportRequest } from './Transfers';
import { Devices } from './Devices';
import { Catalog } from './Catalog';
import { Icon } from './Icon';
import type { ShenIconName } from './icons.generated';
import type { Book, Chapter, Locator } from './types';
import { useEvents } from './useEvents';
import { LoadingBar } from './LoadingBar';
import { useWebTheme, type WebTheme } from './web-theme';

type Tab = 'books' | 'catalog' | 'sources' | 'transfers' | 'devices';
export function App() {
  const [theme, setTheme] = useWebTheme();
  const connection = useSession(); const [tab, setTab] = useState<Tab>('books');
  const [chapter, setChapter] = useState<Chapter>(); const [busy, setBusy] = useState(false); const [error, setError] = useState('');
  const [exporting, setExporting] = useState<ExportRequest>(); const generation = useRef(0); const request = useRef<AbortController | undefined>(undefined);
  const exportGeneration = useRef(0);
  const managementScroll = useRef(0);
  const consumeExport = useCallback(() => setExporting(undefined), []);
  const online = connection.status === 'online';
  const syncScope = connection.session?.hostId && connection.session.id ? JSON.stringify([connection.session.hostId, connection.session.id]) : undefined;
  const eventBook = chapter?.originScope === syncScope ? chapter?.book.id : undefined;
  const eventTopics = chapter ? eventBook ? 'progress,notes,content' : '' : tab === 'books' ? 'books' : tab === 'sources' ? 'sources' : '';
  const events = useEvents(syncScope, online, eventTopics, eventBook);
  async function open(book: Book, index?: number, at?: number, restorePending = index === undefined && at === undefined) {
    if (!chapter) managementScroll.current = window.scrollY;
    const originScope = syncScope;
    const version = ++generation.current; request.current?.abort(); const controller = new AbortController(); request.current = controller;
    setBusy(true); setError(''); const params = new URLSearchParams({ id: book.id });
    if (index !== undefined) params.set('chapter', String(index)); if (at !== undefined) params.set('offset', String(at));
    try { const result = await api<Chapter>(`library/read?${params}`, undefined, controller.signal); if (version === generation.current) setChapter({ ...result, navigationVersion: version, restorePending, readingAction: index !== undefined || at !== undefined, originScope }); }
    catch (failure) { if (version === generation.current && !controller.signal.aborted) setError(messageOf(failure)); }
    finally { if (version === generation.current) setBusy(false); }
  }
  function exportFile(kind: string, book?: Book) { setExporting({ kind, book, nonce: ++exportGeneration.current }); setTab('transfers'); }
  function updateBase(id: string, index: number, base: Locator) { setChapter(current => current?.book.id === id && current.index === index ? { ...current, basePosition: base } : current); }
  function returnToShelf() {
    const version = ++generation.current; request.current?.abort(); setChapter(undefined); setBusy(false);
    window.requestAnimationFrame?.(() => { if (version === generation.current) window.scrollTo(0, managementScroll.current); });
  }
  return <main className={chapter ? "reading-layout" : "management-layout"}>
    <LoadingBar />
    <div className="global-tools">
      <div className={`connection ${connection.status}`} role="status" aria-label={connection.message} title={connection.message}><span>{connection.message}</span>{!online && <button onClick={connection.reconnect}>重新连接</button>}</div>
      {!chapter && <label className="site-theme" title={`页面主题：${theme === 'system' ? '跟随系统' : theme === 'dark' ? '深色' : '浅色'}`}><Icon name={theme === 'dark' ? 'MOON' : theme === 'light' ? 'SUN' : 'LANDSCAPE'} /><select aria-label="页面主题" value={theme} onChange={event => setTheme(event.target.value as WebTheme)}><option value="system">跟随系统</option><option value="light">浅色</option><option value="dark">深色</option></select></label>}
    </div>
    <div className="workspace">
      {(connection.session || chapter) && !chapter && <nav className="tabs" aria-label="主要功能">{([['books', '书架', 'SHELF'], ['catalog', '在线搜书', 'SEARCH'], ['sources', '书源', 'READ'], ['transfers', '传输', 'SWAP'], ['devices', '设备', 'LANDSCAPE']] as [Tab, string, ShenIconName][]).map(([value, label, icon]) => <button key={value} aria-current={tab === value ? 'page' : undefined} onClick={() => setTab(value)}><Icon name={icon} /><span>{label}</span></button>)}</nav>}
      <div className="workspace-content">
    {error && <p role="alert" className="error">{error}</p>}

    {!chapter && eventTopics && online && events.error && !events.connected && <p className="hint" role="status">自动更新暂不可用，正在重新连接。</p>}
    {chapter && chapter.originScope !== syncScope && <p role="alert">当前正文来自另一个配对会话，已暂停发送阅读记录；请返回书架重新打开图书。</p>}
    {connection.status === 'unpaired' && <Pairing onPaired={connection.retry} />}
    {!connection.session && connection.status === 'connecting' && <p>正在检查此浏览器的配对…</p>}
    {!connection.session && connection.status === 'offline' && <p>请确认手机服务已开启，并使用手机显示的访问地址。网络恢复后会自动重连，无须先清除配对。</p>}
    {(connection.session || chapter) && <>
      <div hidden={!!chapter || tab !== 'books'}><Bookshelf key={syncScope || 'unscoped'} scope={syncScope} active={!chapter && tab === 'books'} online={online} refreshVersion={events.versions.books} onRead={book => void open(book)} onExport={exportFile} /></div>
      {chapter ? (chapter.format === 'pdf' || chapter.format === 'comic'
        ? <FixedPageReader key={JSON.stringify([chapter.originScope, chapter.book.id, chapter.revision, chapter.navigationVersion])} chapter={chapter} busy={busy} online={online && chapter.originScope === syncScope} sameSession={chapter.originScope === syncScope} progressVersion={events.versions.progress} progressLive={events.connected} onContinue={() => void open(chapter.book)} onBack={returnToShelf} />
        : <Reader chapter={chapter} busy={busy} online={online && chapter.originScope === syncScope} syncScope={chapter.originScope} progressVersion={events.versions.progress} progressLive={events.connected} notesVersion={events.versions.notes} contentVersion={events.versions.content} onOpen={(book, index, at, restorePending) => void open(book, index, at, restorePending)} onUpdate={updateBase} onBack={returnToShelf} />)
        : tab === 'books' ? null
        : tab === 'sources' ? <Sources online={online} refreshVersion={events.versions.sources} />
        : tab === 'catalog' ? <Catalog online={online} onAdded={() => undefined} />
        : tab === 'transfers' ? <Transfers online={online} exporting={exporting} onExportConsumed={consumeExport} />
        : <Devices online={online} ownId={connection.session?.id} onSessionChange={connection.retry} />}
    </>}
      </div>
    </div>
  </main>;
}
