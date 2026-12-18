import type { useWebProgress, ProgressEvent } from './useWebProgress';
import { progressEventId } from './useWebProgress';
import type { Locator } from './types';

type Progress = ReturnType<typeof useWebProgress>;
function description(locator: Locator) {
  const chapter = typeof locator.chapterTitle === 'string' && locator.chapterTitle ? locator.chapterTitle : `第 ${Number(locator.chapterIndex) + 1} ${locator.pageId ? '页' : '章'}`;
  return `${chapter}${typeof locator.quote === 'string' && locator.quote ? ` · ${locator.quote.slice(0, 80)}` : ''}`;
}
export function ProgressNotice({ progress, onOpen }: { progress: Progress; onOpen: () => void }) {
  const { state } = progress;
  const candidate = state?.status === 'AVAILABLE' ? state.choices[0] : undefined;
  const location = candidate ? description({ ...candidate.locator, quote: '' }) : '';
  const message = state?.status === 'CONFLICT' ? '有多个阅读位置，请选择接续位置'
    : candidate ? `${candidate.deviceName || '其他设备'}的新位置：${location}` : '';
  return <div className="reader-progress-notice" hidden={!message}>
    <span role="status" aria-live="polite">{message}</span>
    <button onClick={onOpen}>查看接续</button>
  </div>;
}
export function ProgressPanel({ progress, online, onContinue }: { progress: Progress; online: boolean; onContinue: () => void }) {
  const { state } = progress;
  function candidate(event: ProgressEvent) {
    return <div className="panel" key={progressEventId(event)}><strong>{event.deviceName || '阅读设备'}</strong><p className="note-quote">{description(event.locator)}</p>
      {event.recordedAt > 0 && <p className="hint">{new Date(event.recordedAt).toLocaleString()}</p>}
      <button disabled={!online || progress.busy} onClick={async () => {
        if (await progress.choose(event)) onContinue();
      }}>{JSON.stringify(event.locator) === JSON.stringify(state?.current) ? '保留在这里' : '从此位置继续'}</button></div>;
  }
  return <section className="progress-panel" aria-label="跨端接续">
    <label className="check-label"><input type="checkbox" checked={progress.enabled} onChange={event => progress.setEnabled(event.target.checked)} />跨端自动接续</label>
    {progress.enabled ? <>
      <p role="status">{!progress.ready ? '正在建立阅读会话；成功前可继续阅读，当前位置保留在此浏览器。' : progress.busy ? '正在确认阅读位置…' : progress.queued ? `有 ${progress.queued} 条待确认记录，断网后会保留并重试。` : state?.status === 'CONFLICT' ? '有其他设备的阅读位置，请选择接续位置。' : online ? '实际阅读动作会自动保存；手机已有新位置时保留双方候选。' : '已离线，阅读动作暂存浏览器队列。'}</p>
      {progress.error && <p role="alert" className="error">{progress.error}</p>}
      {online && !progress.live && <p className="hint">实时通知正在连接，期间会定期检查接续位置。</p>}
      {progress.error && <button disabled={!online || progress.busy} onClick={() => {
        if (confirm('将重新打开手机的最新正文并建立新阅读会话。旧的未确认记录原样保留，不会套用到新版本。继续？')) { progress.restart(); onContinue(); }
      }}>保留旧队列，重新建立会话</button>}
      <div className="actions"><button disabled={!online || progress.busy} onClick={progress.retry}>重试／刷新接续状态</button>{state?.current && <button disabled={!online || progress.busy} onClick={onContinue}>打开手机已保存的位置</button>}</div>
      {state?.status === 'CONFLICT' && <><p className="hint">位置不会按时间或阅读百分比互相覆盖。选择前先确认待提交动作；候选若变化，会保留记录并请你重新选择。当前页面不会自动跳转。</p><div className="list">{state.choices.map(candidate)}</div></>}
      {state?.status === 'AVAILABLE' && <><p className="hint">其他设备有可接续的位置，当前页面不会自动跳转。</p><div className="list">{state.choices.map(candidate)}</div></>}
      {!!state?.history.length && <details><summary>历史阅读位置（{state.history.length}）</summary><div className="list notes-list">{[...state.history].reverse().map(candidate)}</div></details>}
    </> : <p className="hint">已暂停自动接续，未确认队列仍保留。可使用“保存位置，回手机接续”手动交接。</p>}
  </section>;
}
