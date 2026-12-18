import { useEffect, useState } from 'react';
import { api, messageOf } from './api';

type Ticket = { id: string; proof: string };
export function Pairing({ onPaired }: { onPaired: () => void }) {
  const [ticket, setTicket] = useState<Ticket>();
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    if (!ticket) return;
    let disposed = false;
    let timer: ReturnType<typeof setTimeout>;
    let controller: AbortController | undefined;
    async function poll() {
      if (disposed || document.hidden) return;
      clearTimeout(timer); controller?.abort(); const current = new AbortController(); controller = current;
      try {
        const result = await api<{ status: string }>('pairing/result', ticket, current.signal);
        if (disposed || current.signal.aborted || controller !== current) return;
        if (result.status === 'approved') { setTicket(undefined); onPaired(); return; }
        if (result.status === 'denied') { setTicket(undefined); setError('手机已拒绝配对。'); return; }
        timer = setTimeout(poll, 1500);
      } catch (failure) {
        if (!disposed && !current.signal.aborted && controller === current) setError(messageOf(failure));
      }
    }
    const resume = () => { clearTimeout(timer); if (!document.hidden) void poll(); else controller?.abort(); };
    void poll(); document.addEventListener('visibilitychange', resume);
    return () => { disposed = true; clearTimeout(timer); controller?.abort(); document.removeEventListener('visibilitychange', resume); };
  }, [ticket, onPaired]);
  return <section className="pair panel">
    <h2>连接手机</h2>
    <p>请求配对后，在手机“设置 → 局域网与网页阅读 → 服务与配对”中确认即可。若手机上设置了配对密码，请在下方输入该密码。</p>
    <p className="hint">HTTP 传输未加密，请在可信局域网使用。</p>
    {error && <p role="alert" className="error">{error}</p>}
    <form onSubmit={async event => {
      event.preventDefault(); setBusy(true); setError('');
      const data = new FormData(event.currentTarget);
      try { setTicket(await api<Ticket>('pairing/request', { code: data.get('code'), name: data.get('name') })); }
      catch (failure) { setError(messageOf(failure)); } finally { setBusy(false); }
    }}>
      <label>设备名称<input name="name" required maxLength={40} defaultValue="我的电脑" autoComplete="off" disabled={!!ticket} /></label>
      <label>配对密码（手机设置密码时才需要）<input name="code" pattern="[0-9]{6}" inputMode="numeric" maxLength={6} autoComplete="off" disabled={!!ticket} placeholder="没有设置可留空" /></label>
      <button className="button-primary" disabled={busy || !!ticket}>请求配对</button>
    </form>
    {ticket && <><p role="status">请在手机确认配对请求。网络中断后可点击重试，配对记录不会清除。</p>
      <button onClick={() => setTicket({ ...ticket })}>重新检查结果</button>
      <button onClick={() => { setTicket(undefined); setError('请按手机上的提示重新发起配对。'); }}>重新开始配对</button></>}
  </section>;
}
