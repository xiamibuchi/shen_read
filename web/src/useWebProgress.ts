import { useEffect, useRef, useState } from 'react';
import { api, ApiError, messageOf } from './api';
import { createProgressWake, shouldPollProgress } from './progress-recovery';
import { acknowledge, checkpoint, claimQueue, enqueueChoice, enqueuePosition, ensureQueue, progressTab, progressUuid, queuedFor, releaseQueue, renewProgressTab, type ProgressPosition, type ProgressQueue } from './progress-store';
import type { Locator } from './types';

export type ProgressEvent = { id?: string; deviceId: string; deviceName: string; clock: Record<string, number>; locator: Locator; recordedAt: number };
export type WebProgressState = { sessionId: string; sequence: number; status: 'READY' | 'SAVED' | 'AVAILABLE' | 'CONFLICT'; current?: Locator; choices: ProgressEvent[]; history: ProgressEvent[]; saved?: Locator; message: string };
export function progressEventId(event: ProgressEvent) { return event.id || `${event.deviceId}:${event.clock[event.deviceId]}`; }
const sameHeads = (a: WebProgressState, b: WebProgressState) => JSON.stringify(a.choices.map(progressEventId).sort()) === JSON.stringify(b.choices.map(progressEventId).sort()) && JSON.stringify(a.current || null) === JSON.stringify(b.current || null);
type Actor = { record: (position: ProgressPosition) => void; flush: (force?: boolean) => Promise<boolean>; choose: (event: ProgressEvent) => Promise<boolean>; wake: () => void };

export function useWebProgress(scope: string | undefined, bookId: string, online: boolean, onCurrent: (locator: Locator) => void, refreshVersion = 0, live = false) {
  const [enabled, updateEnabled] = useState(() => { try { return localStorage.getItem('shenread-web-auto-progress') !== 'off'; } catch { return true; } });
  const [state, setState] = useState<WebProgressState>(); const [error, setError] = useState('');
  const [busy, setBusy] = useState(false); const [ready, setReady] = useState(false); const [queued, setQueued] = useState(0);
  const [sessionGeneration, setSessionGeneration] = useState(0);
  const actor = useRef<Actor | undefined>(undefined); const current = useRef({ online, onCurrent, enabled, scope, live }); current.current = { online, onCurrent, enabled, scope, live };
  useEffect(() => {
    setState(undefined); setError(''); setReady(false); setQueued(0); setBusy(false);
    if (!scope || !enabled) { actor.current = undefined; return; }
    let disposed = false; let sessionId = ''; let key = ''; let opened = false;
    let active: Promise<boolean> | undefined; let retryDelay = 5_000;
    let stateNow: WebProgressState | undefined; let pendingWrites = Promise.resolve();
    let actionTimer: ReturnType<typeof setTimeout>; let pollTimer: ReturnType<typeof setTimeout>; let retryTimer: ReturnType<typeof setTimeout>;
    const holder = progressUuid(); const path = `library/${encodeURIComponent(bookId)}/progress`;
    const recoveryRetry = new Map<string, number>();
    const canSend = () => current.current.online && current.current.enabled && current.current.scope === scope;
    const canRefresh = () => !disposed && !document.hidden && !!key && canSend();
    const wake = createProgressWake(canRefresh, () => flush());
    const shouldPoll = () => !disposed && shouldPollProgress(canSend(), !document.hidden, current.current.live);
    function schedulePoll() {
      clearTimeout(pollTimer);
      if (shouldPoll()) pollTimer = setTimeout(() => { void wake().finally(schedulePoll); }, 15_000);
    }
    function scheduleRetry(delay: number) {
      clearTimeout(retryTimer);
      if (canRefresh()) retryTimer = setTimeout(() => void wake(), delay);
    }
    const accept = (next: WebProgressState) => {
      if (next.sessionId !== sessionId || stateNow && next.sequence < stateNow.sequence) return;
      stateNow = next;
      if (!disposed) { setState(next); if (next.current) current.current.onCurrent(next.current); }
    };
    const count = async () => { const records = await queuedFor(scope, bookId); if (!disposed) setQueued(records.reduce((sum, record) => sum + Number(!!record.pending) + Number(!!record.latest), 0)); return records; };
    async function process(record: ProgressQueue, force: boolean) {
      if (!canSend()) return;
      const initial = await api<WebProgressState>(`${path}/open`, { sessionId: record.sessionId });
      await checkpoint(record.key, initial.sequence);
      if (record.key === key) { opened = true; if (!disposed) setReady(true); accept(initial); }
      if (initial.status === 'CONFLICT' && !record.pending && !force) return;
      for (let pass = 0; pass < 4; pass++) {
        if (!canSend()) break;
        const claimed = await claimQueue(record.key, holder); if (!claimed?.pending) break;
        const operation = claimed.pending;
        try {
          const receipt = await api<WebProgressState>(`${path}${operation.kind === 'choose' ? '/choose' : ''}`, operation.body);
          await acknowledge(record.key, holder, operation.body.requestId, receipt.sequence);
          // A replayed receipt can describe an older transaction. Read the current candidate set separately.
          const latest = await api<WebProgressState>(`${path}?sessionId=${encodeURIComponent(record.sessionId)}`);
          await checkpoint(record.key, latest.sequence);
          if (record.key === key) accept(latest);
          if (latest.status === 'CONFLICT') break;
        } catch (failure) {
          await releaseQueue(record.key, holder); throw failure;
        }
      }
    }
    async function flush(force = false) {
      while (active) await active;
      if (!key || !canSend()) return false;
      const work = runFlush(force);
      active = work;
      try { return await work; } finally { active = undefined; }
    }
    async function runFlush(force: boolean) {
      await pendingWrites;
      if (!canSend()) return false;
      clearTimeout(retryTimer);
      if (!disposed) { setBusy(true); setError(''); }
      try {
        const records = await count();
        if (disposed && !records.length) return true;
        // Recover immutable requests under their original host, pairing owner, book and tab session.
        let recoveryError = '';
        for (const record of records.filter(record => record.key !== key)) {
          if (!force && (recoveryRetry.get(record.key) || 0) > Date.now()) continue;
          try { await process(record, force); recoveryRetry.delete(record.key); }
          catch (failure) { recoveryRetry.set(record.key, Date.now() + 60_000); recoveryError = `另一个标签页的待提交位置暂未恢复：${messageOf(failure)}`; }
        }
        const own = await ensureQueue(scope!, bookId, sessionId);
        if (own.pending || own.latest || !opened) await process(own, force);
        else {
          const next = await api<WebProgressState>(`${path}?sessionId=${encodeURIComponent(sessionId)}`);
          await checkpoint(key, next.sequence); accept(next);
        }
        const remaining = await count();
        retryDelay = 5_000;
        const ownRemaining = remaining.find(record => record.key === key);
        if (ownRemaining?.pending || ownRemaining?.latest && stateNow?.status !== 'CONFLICT') scheduleRetry(retryDelay);
        else if (remaining.some(record => record.key !== key && (record.pending || recoveryRetry.has(record.key)))) scheduleRetry(60_000);
        if (!disposed && recoveryError) setError(recoveryError);
        return true;
      } catch (failure) {
        if (!disposed) setError(messageOf(failure));
        if (failure instanceof ApiError && (failure.status === 0 || failure.status === 408 || failure.status === 429 || failure.status >= 500)) {
          scheduleRetry(retryDelay); retryDelay = Math.min(60_000, retryDelay * 2);
        }
        return false;
      } finally { if (!disposed) setBusy(false); }
    }
    async function choose(event: ProgressEvent) {
      const shown = stateNow;
      if (!shown || !await flush(true) || !stateNow) return false;
      if (!sameHeads(shown, stateNow)) { if (!disposed) setError('可选阅读位置已变化，请查看更新后的列表再选择。'); return false; }
      try {
        await enqueueChoice(key, { eventId: progressEventId(event), expectedHeads: shown.choices.map(progressEventId), expectedPosition: shown.current || null });
        await count();
        return await flush(true) && !disposed && !!stateNow && stateNow.sequence > shown.sequence &&
          JSON.stringify(stateNow.current) === JSON.stringify(event.locator);
      } catch (failure) { if (!disposed) setError(messageOf(failure)); return false; }
    }
    function record(position: ProgressPosition) {
      if (!opened || !key) { if (!disposed) setError('自动接续尚未建立，当前位置已保留在本页；连接完成后可点击立即保存。'); return; }
      pendingWrites = pendingWrites.then(async () => { await enqueuePosition(key, position); await count(); }).catch(failure => { if (!disposed) setError(messageOf(failure)); });
      clearTimeout(actionTimer); actionTimer = setTimeout(() => void flush(), 1500);
    }
    const refresh = () => { schedulePoll(); void wake(); };
    const instance: Actor = { record, flush, choose, wake: refresh }; actor.current = instance;
    void (async () => {
      try {
        sessionId = await progressTab(); const own = await ensureQueue(scope, bookId, sessionId);
        key = own.key; opened = !!own.opened; if (!disposed) setReady(opened);
        await count(); if (!disposed) refresh();
      } catch (failure) { if (!disposed) setError(messageOf(failure)); }
    })();
    const visible = () => {
      clearTimeout(pollTimer); clearTimeout(actionTimer); clearTimeout(retryTimer);
      if (document.hidden) void flush(); else refresh();
    };
    document.addEventListener('visibilitychange', visible);
    return () => {
      disposed = true; clearTimeout(actionTimer); clearTimeout(pollTimer); clearTimeout(retryTimer); document.removeEventListener('visibilitychange', visible);
      // This is best effort; the IndexedDB operation remains authoritative if the page closes first.
      if (current.current.enabled && current.current.scope === scope) void flush();
      if (actor.current === instance) actor.current = undefined;
    };
  }, [scope, bookId, enabled, sessionGeneration]);
  useEffect(() => { actor.current?.wake(); }, [online, live, refreshVersion]);
  function setEnabled(value: boolean) { try { localStorage.setItem('shenread-web-auto-progress', value ? 'on' : 'off'); } catch { /* Preference remains local to this view. */ } updateEnabled(value); }
  return { enabled, setEnabled, state, error, ready, busy, queued, live,
    record: (position: ProgressPosition) => actor.current?.record(position),
    restart: () => { renewProgressTab(); setSessionGeneration(value => value + 1); },
    syncNow: async (position: ProgressPosition) => { actor.current?.record(position); return await actor.current?.flush(true); },
    retry: () => actor.current?.wake(), choose: (event: ProgressEvent) => actor.current?.choose(event) };
}
