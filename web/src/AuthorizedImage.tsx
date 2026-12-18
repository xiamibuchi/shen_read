import { useEffect, useRef, useState, type ReactEventHandler } from 'react';
import { authorizedFetch, messageOf, responseError } from './api';

/** Covers recover short sessions through the same request path as application actions. */
export function AuthorizedImage({ path, alt, className, lazy = true, page = false, releaseOutside = false, onLoad }: {
  path: string; alt: string; className?: string; lazy?: boolean; page?: boolean;
  releaseOutside?: boolean; onLoad?: ReactEventHandler<HTMLImageElement>;
}) {
  const element = useRef<HTMLSpanElement>(null); const [visible, setVisible] = useState(!lazy);
  const [source, setSource] = useState<string>(); const [error, setError] = useState(''); const [retry, setRetry] = useState(0);
  useEffect(() => {
    if (!lazy || typeof IntersectionObserver === 'undefined') { setVisible(true); return; }
    const observer = new IntersectionObserver(entries => {
      const nearby = entries.some(entry => entry.isIntersecting);
      if (releaseOutside) setVisible(nearby);
      else if (nearby) { setVisible(true); observer.disconnect(); }
    }, { rootMargin: '160px' });
    if (element.current) observer.observe(element.current);
    return () => observer.disconnect();
  }, [lazy, path, releaseOutside]);
  useEffect(() => {
    setSource(undefined); setError(''); if (!visible) return;
    const controller = new AbortController(); let objectUrl: string | undefined; let disposed = false;
    const timer = setTimeout(() => controller.abort(), 30_000);
    void (async () => {
      try {
        const response = await authorizedFetch(path, { signal: controller.signal });
        if (!response.ok) { const value = await responseError(response); throw new Error(value || `读取图片失败（${response.status}）`); }
        const type = response.headers.get('Content-Type')?.split(';')[0] || '';
        if (!['image/png', 'image/jpeg', 'image/webp', 'image/gif'].includes(type)) throw new Error('手机返回了不支持的图片格式。');
        const blob = await response.blob();
        if (blob.size > 8 * 1024 * 1024) throw new Error(page ? '页面图片过大。' : '封面图片过大，请在手机重新设置。');
        if (disposed || controller.signal.aborted) return;
        objectUrl = URL.createObjectURL(blob); setSource(objectUrl);
      } catch (failure) { if (!disposed) setError(controller.signal.aborted ? '图片读取超时，可重试。' : messageOf(failure)); }
      finally { clearTimeout(timer); }
    })();
    return () => { disposed = true; clearTimeout(timer); controller.abort(); if (objectUrl) URL.revokeObjectURL(objectUrl); };
  }, [path, visible, retry, page]);
  return <span ref={element} className={className} role={source ? undefined : 'img'} aria-label={source ? undefined : alt}>
    {error ? <><span role="status">{page ? error : ''}</span><button type="button" title={error} onClick={() => setRetry(value => value + 1)}>{page ? '重试本页' : '重试封面'}</button></>
      : source ? <img className={className} src={source} alt={alt} onLoad={onLoad} onError={() => setError('图片解码失败，可重试。')} /> : <span aria-hidden="true" className={page ? 'page-image-placeholder' : undefined}>{page ? '' : '▧'}</span>}
  </span>;
}
