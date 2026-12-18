import { useEffect, useState } from 'react';
import { api, messageOf } from './api';
import type { Device } from './types';

export function Devices({ online, ownId, onSessionChange }: { online: boolean; ownId?: string; onSessionChange: () => void }) {
  const [devices, setDevices] = useState<Device[]>([]); const [error, setError] = useState(''); const [revision, setRevision] = useState(0);
  useEffect(() => {
    if (!online) return;
    const controller = new AbortController();
    api<Device[]>('devices', undefined, controller.signal).then(setDevices).catch(failure => { if (!controller.signal.aborted) setError(messageOf(failure)); });
    return () => controller.abort();
  }, [online, revision]);
  return <section><div className="section-heading"><h2>已配对设备</h2><button disabled={!online} onClick={() => setRevision(value => value + 1)}>刷新</button></div>
    <p className="hint">配对设备可使用全部功能。重命名不改变设备身份；连接状态仅根据最近请求判断。</p>
    <button className="button-danger" disabled={!online} onClick={async () => { if (!confirm('撤销全部设备配对？所有设备将需要重新配对，进行中的操作会停止。')) return; try { await api('devices/revoke-all', { confirm: true }); onSessionChange(); } catch (failure) { setError(messageOf(failure)); } }}>撤销全部设备</button>
    {error && <p role="alert" className="error">{error}</p>}
    <div className="list">{devices.map(device => <section className="panel" key={device.id}><h3>{device.name}</h3><p>{device.platform || '设备'} · {device.id.slice(0, 8)} · {device.connection === 'ONLINE' ? '最近有连接' : '连接状态未报告'}</p>
      {device.lastConnectedAt && <p className="hint">最近连接：{new Date(device.lastConnectedAt).toLocaleString()}</p>}
      <div className="actions"><button disabled={!online} onClick={async () => { const name = prompt('设备备注名称', device.name); if (!name?.trim()) return; try { await api('devices/rename', { id: device.id, name }); setRevision(value => value + 1); onSessionChange(); } catch (failure) { setError(messageOf(failure)); } }}>重命名</button><button disabled={!online} onClick={async () => { try { await api('devices/disconnect', { id: device.id }); setRevision(value => value + 1); if (device.id === ownId) onSessionChange(); } catch (failure) { setError(messageOf(failure)); } }}>断开会话</button><button className="button-danger" disabled={!online} onClick={async () => { if (!confirm(`撤销“${device.name}”的配对？此设备将需要重新配对。`)) return; try { await api('devices/revoke', { id: device.id }); setRevision(value => value + 1); if (device.id === ownId) onSessionChange(); } catch (failure) { setError(messageOf(failure)); } }}>撤销配对</button></div>
    </section>)}</div>
  </section>;
}
