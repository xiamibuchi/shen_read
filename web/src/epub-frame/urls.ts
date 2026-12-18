const ORIGIN = 'https://shenread-publication.invalid/';
export function resolvePublicationHref(base: string, reference: string): { href: string; fragment: string } | undefined {
  try {
    if (!reference || reference.length > 4096 || /[\u0000-\u0020\\]/u.test(reference)) return undefined;
    const url = new URL(reference, ORIGIN + base);
    if (url.origin !== ORIGIN.slice(0, -1) || url.search || url.username || url.password) return undefined;
    const raw = reference.split('#', 1)[0];
    const decoded = decodeURIComponent(raw);
    if (decoded.includes('%') || decoded.includes('\\') || decoded.includes(':') || decoded.startsWith('/')) return undefined;
    const segments = decodeURIComponent(base).split('/').slice(0, -1);
    if (raw) for (const part of decoded.split('/')) {
      if (part === '..') { if (!segments.length) return undefined; segments.pop(); }
      else if (part && part !== '.') segments.push(part);
    }
    const href = raw ? segments.map(encodeURIComponent).join('/') : base;
    if (!href) return undefined;
    return { href, fragment: url.hash };
  } catch { return undefined; }
}
