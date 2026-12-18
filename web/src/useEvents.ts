import { useEffect, useState } from 'react';
import { messageOf, restoreSession } from './api';
import { shenread } from './generated/lan.js';

export type EventTopic = 'books' | 'sources' | 'progress' | 'notes' | 'content';
type EventBatch = { cursor: string; reset: boolean; changes: { topic: EventTopic; bookIds: string[] }[] };
const emptyVersions = { books: 0, sources: 0, progress: 0, notes: 0, content: 0 };

/** One WebSocket for the visible page; events contain flags, never book/rule content. */
export function useEvents(scope: string | undefined, online: boolean, topics: string, bookId?: string) {
  const [versions, setVersions] = useState(emptyVersions); const [connected, setConnected] = useState(false); const [error, setError] = useState('');
  useEffect(() => {
    setConnected(false); setError('');
    if (!scope || !online || !topics) return;
    const subscribed = topics.split(',') as EventTopic[];
    const key = `shenread-event-cursor:${JSON.stringify([scope, topics, bookId || ''])}`;
    let cursor: string | undefined; try { cursor = sessionStorage.getItem(key) || undefined; } catch { /* In-memory cursor still works. */ }
    let disposed = false; let socket: WebSocket | undefined; let generation = 0; let delay = 1000;
    let retryTimer: ReturnType<typeof setTimeout>; let mergeTimer: ReturnType<typeof setTimeout>;
    let heartbeat: ReturnType<typeof setTimeout>;
    const pending = new Set<EventTopic>(); let reloadOnVisible = false;
    const flush = () => {
      clearTimeout(mergeTimer);
      if (!pending.size || disposed) return;
      if (document.hidden) { reloadOnVisible = true; pending.clear(); return; }
      const changed = [...pending]; pending.clear();
      setVersions(value => { const next = { ...value }; changed.forEach(topic => { next[topic]++; }); return next; });
    };
    const notify = (batch: EventBatch) => {
      const changes = batch.reset ? subscribed.filter(topic => topic !== 'content') : batch.changes.filter(change =>
        subscribed.includes(change.topic) && (!change.bookIds?.length || !!bookId && change.bookIds.includes(bookId)),
      ).map(change => change.topic);
      changes.forEach(topic => pending.add(topic));
      // Fixed coalescing window rather than trailing debounce: continuous phone changes still render.
      if (pending.size && !mergeTimer) mergeTimer = setTimeout(() => { mergeTimer = undefined!; flush(); }, batch.reset ? 0 : 750);
    };
    async function connect() {
      if (disposed || document.hidden) return;
      clearTimeout(retryTimer); const current = ++generation;
      try {
        await restoreSession();
        if (disposed || document.hidden || current !== generation) return;
        const url = new URL('/api/v1/events/ws', location.href); url.protocol = url.protocol === 'https:' ? 'wss:' : 'ws:';
        const connection = new WebSocket(url); socket = connection; connection.binaryType = 'arraybuffer';
        const disconnected = () => {
          if (disposed || current !== generation || socket !== connection || document.hidden) return;
          clearTimeout(heartbeat);
          socket = undefined; setConnected(false); setError('自动更新连接已断开');
          retryTimer = setTimeout(connect, delay); delay = Math.min(15_000, delay * 2);
        };
        const expectBatch = () => {
          clearTimeout(heartbeat);
          heartbeat = setTimeout(() => { disconnected(); connection.close(); }, 35_000);
        };
        expectBatch();
        connection.onopen = () => {
          if (disposed || current !== generation) { connection.close(); return; }
          const subscription = shenread.lan.v1.EventSubscription.create({ cursor, topics: subscribed, bookId });
          connection.send(new Uint8Array(shenread.lan.v1.EventSubscription.encode(subscription).finish()));
        };
        connection.onmessage = event => {
          if (disposed || current !== generation || socket !== connection || !(event.data instanceof ArrayBuffer)) return;
          try {
            const decoded = shenread.lan.v1.EventBatch.decode(new Uint8Array(event.data));
            const batch = { cursor: decoded.cursor, reset: decoded.reset, changes: decoded.changes.map(change => ({ topic: change.topic as EventTopic, bookIds: change.bookIds || [] })) } satisfies EventBatch;
            cursor = batch.cursor; try { sessionStorage.setItem(key, cursor); } catch { /* Optional reconnect shortcut. */ }
            setConnected(true); setError(''); delay = 1000; expectBatch(); notify(batch);
          } catch { connection.close(); }
        };
        connection.onclose = disconnected;
      } catch (failure) {
        if (disposed || current !== generation || document.hidden) return;
        setConnected(false); setError(messageOf(failure)); retryTimer = setTimeout(connect, delay); delay = Math.min(15_000, delay * 2);
      }
    }
    const visible = () => {
      clearTimeout(retryTimer); clearTimeout(heartbeat); generation++; socket?.close(); socket = undefined; setConnected(false);
      if (document.hidden) {
        if (pending.size) reloadOnVisible = true;
        clearTimeout(mergeTimer); mergeTimer = undefined!; pending.clear();
      } else {
        // The cursor may already include notifications discarded during hiding: refresh the page snapshot.
        if (reloadOnVisible) { subscribed.filter(topic => topic !== 'content').forEach(topic => pending.add(topic)); reloadOnVisible = false; flush(); }
        void connect();
      }
    };
    void connect(); document.addEventListener('visibilitychange', visible);
    return () => { disposed = true; generation++; socket?.close(); clearTimeout(retryTimer); clearTimeout(mergeTimer); clearTimeout(heartbeat); document.removeEventListener('visibilitychange', visible); };
  }, [scope, online, topics, bookId]);
  return { versions, connected, error };
}
