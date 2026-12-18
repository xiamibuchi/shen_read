import { useEffect, useState } from 'react';
import { watchRequests } from './request-progress';

/** A short delay avoids flashing the line for fast requests. */
export function LoadingBar() {
  const [visible, setVisible] = useState(false);
  useEffect(() => {
    let show: ReturnType<typeof setTimeout> | undefined;
    let hide: ReturnType<typeof setTimeout> | undefined;
    let shownAt = 0;
    const unwatch = watchRequests(active => {
      clearTimeout(show); clearTimeout(hide);
      if (active) {
        show = setTimeout(() => { shownAt = Date.now(); setVisible(true); }, 150);
      } else {
        hide = setTimeout(() => { shownAt = 0; setVisible(false); }, Math.max(0, shownAt ? 250 - (Date.now() - shownAt) : 0));
      }
    });
    return () => { unwatch(); clearTimeout(show); clearTimeout(hide); };
  }, []);
  return <div className={`loading-line${visible ? ' active' : ''}`} role="progressbar" aria-label="正在加载" aria-hidden={!visible} />;
}
