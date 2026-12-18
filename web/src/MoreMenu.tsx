import { useEffect, useRef, useState, type ReactNode } from 'react';
import { Icon } from './Icon';

export function MoreMenu({ label, children }: { label: string; children: ReactNode }) {
  const host = useRef<HTMLDetailsElement>(null);
  const menu = useRef<HTMLDivElement>(null);
  const [position, setPosition] = useState({ left: 16, top: 16 });
  useEffect(() => {
    const outside = (event: PointerEvent) => {
      if (host.current && !host.current.contains(event.target as Node)) host.current.open = false;
    };
    const escape = (event: KeyboardEvent) => {
      if (event.key === 'Escape' && host.current?.open) {
        event.stopPropagation(); host.current.open = false; host.current.querySelector('summary')?.focus();
      }
    };
    const resize = () => { if (host.current) host.current.open = false; };
    document.addEventListener('pointerdown', outside); document.addEventListener('keydown', escape);
    window.addEventListener('resize', resize);
    return () => { document.removeEventListener('pointerdown', outside); document.removeEventListener('keydown', escape); window.removeEventListener('resize', resize); };
  }, []);
  return <details className="more-menu" ref={host} onToggle={() => {
    if (!host.current?.open || !menu.current) return;
    const anchor = host.current.querySelector('summary')!.getBoundingClientRect();
    const panel = menu.current.getBoundingClientRect();
    const top = anchor.bottom + 8 + panel.height <= innerHeight - 16 ? anchor.bottom + 8 : anchor.top - panel.height - 8;
    setPosition({ left: Math.max(16, Math.min(anchor.left, innerWidth - panel.width - 16)), top: Math.max(16, top) });
  }}>
    <summary aria-label={label}><Icon name="MORE" /><span>管理</span></summary>
    <div className="menu-actions" ref={menu} style={position} onClick={event => {
      if ((event.target as Element).closest('button') && host.current) host.current.open = false;
    }}>{children}</div>
  </details>;
}
