import { useCallback, useEffect, useRef, useState } from 'react';
import { api, ApiError, messageOf, restoreSession } from './api';
import type { Session } from './types';

export function usePageVisible() {
  const [visible, setVisible] = useState(() => !document.hidden);
  useEffect(() => { const changed = () => setVisible(!document.hidden); document.addEventListener('visibilitychange', changed); return () => document.removeEventListener('visibilitychange', changed); }, []);
  return visible;
}

export function useSession() {
  const [session, setSession] = useState<Session>();
  const [status, setStatus] = useState<'connecting' | 'online' | 'offline' | 'unpaired'>('connecting');
  const [message, setMessage] = useState('正在连接手机…');
  const [generation, setGeneration] = useState(0);
  const retry = useCallback(() => setGeneration(value => value + 1), []);
  const reconnect = useCallback(() => {
    void restoreSession(true).catch(() => undefined).finally(() => setGeneration(value => value + 1));
  }, []);
  useEffect(() => {
    let disposed = false;
    let delay = 1500;
    let timer: ReturnType<typeof setTimeout>;
    let controller: AbortController | undefined;
    async function check() {
      if (disposed || document.hidden) return;
      clearTimeout(timer); controller?.abort(); const current = new AbortController(); controller = current;
      try {
        const value = await api<Session>('library/session', undefined, current.signal);
        if (disposed || current.signal.aborted || controller !== current) return;
        setSession(current => current && current.id === value.id && current.hostId === value.hostId && current.device === value.device && current.host === value.host ? current : value);
        setStatus('online'); setMessage(`已连接 ${value.host}`); delay = 1500;
        timer = setTimeout(check, 15_000);
      } catch (error) {
        if (disposed || current.signal.aborted || controller !== current) return;
        const unauthorized = error instanceof ApiError && error.status === 401;
        setStatus(unauthorized ? 'unpaired' : 'offline'); setMessage(messageOf(error));
        if (!unauthorized) { timer = setTimeout(check, delay); delay = Math.min(delay * 2, 30_000); }
      }
    }
    const visible = () => {
      clearTimeout(timer);
      if (!document.hidden) void check(); else controller?.abort();
    };
    void check(); document.addEventListener('visibilitychange', visible); window.addEventListener('online', visible);
    return () => { disposed = true; clearTimeout(timer); controller?.abort(); document.removeEventListener('visibilitychange', visible); window.removeEventListener('online', visible); };
  }, [generation]);
  return { session, status, message, retry, reconnect };
}

export function useVisibleTask<T extends { state: string }>(path: string | undefined, enabled = true) {
  const [task, setTask] = useState<T>();
  const [error, setError] = useState('');
  const retryRef = useRef<() => void>(() => {});
  useEffect(() => {
    if (!path || !enabled) { setTask(undefined); setError(''); return; }
    let disposed = false;
    let timer: ReturnType<typeof setTimeout>;
    let controller: AbortController | undefined;
    async function poll() {
      if (disposed || document.hidden) return;
      clearTimeout(timer); controller?.abort(); const current = new AbortController(); controller = current;
      try {
        const next = await api<T>(path!, undefined, current.signal);
        if (disposed || current.signal.aborted || controller !== current) return;
        setTask(next); setError('');
        if (!['completed', 'failed', 'cancelled', 'COMPLETED', 'FAILED', 'CANCELLED'].includes(next.state)) timer = setTimeout(poll, 2000);
      } catch (failure) {
        if (!disposed && !current.signal.aborted && controller === current) setError(messageOf(failure));
      }
    }
    retryRef.current = () => void poll();
    const visible = () => { clearTimeout(timer); if (!document.hidden) void poll(); else controller?.abort(); };
    setTask(undefined); setError(''); void poll(); document.addEventListener('visibilitychange', visible);
    return () => { disposed = true; clearTimeout(timer); controller?.abort(); document.removeEventListener('visibilitychange', visible); };
  }, [path, enabled]);
  return { task, error, retry: () => retryRef.current() };
}
