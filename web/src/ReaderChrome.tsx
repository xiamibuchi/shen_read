import { useEffect, useId, useRef, type ReactNode, type RefObject } from 'react';
import { Icon } from './Icon';
import type { ShenIconName } from './icons.generated';

export function ReaderTopbar({ title, subtitle, onBack }: { title: string; subtitle?: string; onBack: () => void }) {
  return <header className="reader-topbar">
    <button onClick={onBack}>返回书架</button>
    <div className="reader-book-title"><h2>{title}</h2>{subtitle && <span>{subtitle}</span>}</div>
  </header>;
}

export type ReaderTool<Key extends string> = { id: Key; label: string; icon: ShenIconName; attention?: boolean; preserveSelection?: boolean };

export function ReaderTools<Key extends string>({ tools, active, onOpen }: {
  tools: readonly ReaderTool<Key>[]; active?: Key; onOpen: (tool: Key) => void;
}) {
  const prefix = useId();
  return <nav className="reader-tools" aria-label="阅读工具">
    {tools.map(tool => {
      const tooltip = `${prefix}-${tool.id}`;
      return <button key={tool.id} className={tool.attention ? 'tool-button reader-attention' : 'tool-button'}
        aria-label={tool.label} aria-describedby={tooltip} aria-haspopup="dialog" aria-expanded={active === tool.id}
        onMouseDown={event => { if (tool.preserveSelection) event.preventDefault(); }} onClick={() => onOpen(tool.id)}>
        <Icon name={tool.icon} /><span className="tool-tip" role="tooltip" id={tooltip}>{tool.label}</span>
      </button>;
    })}
  </nav>;
}

export function ReaderToolDialog({ title, open, onClose, children, dialogRef }: {
  title: string; open: boolean; onClose: () => void; children: ReactNode; dialogRef?: RefObject<HTMLDialogElement | null>;
}) {
  const ownRef = useRef<HTMLDialogElement>(null);
  const element = dialogRef ?? ownRef;
  const titleId = useId();
  useEffect(() => {
    const dialog = element.current;
    if (open && dialog && !dialog.open) dialog.showModal();
    else if (!open && dialog?.open) dialog.close();
  }, [element, open]);
  return <dialog className="reader-tool-dialog" ref={element} onCancel={onClose} onClose={onClose}
    onClick={event => { if (event.target === event.currentTarget) onClose(); }} aria-labelledby={titleId}>
    <div className="reader-panel-heading"><h3 id={titleId}>{title}</h3><button onClick={onClose} aria-label="关闭阅读工具">关闭</button></div>
    <div className="reader-panel-body">{children}</div>
  </dialog>;
}
