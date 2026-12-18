const prefix = 'shenread-shelf-v1:';
const maxPages = 20;
type Cache = { groups?: unknown; pages: Record<string, unknown> };

function load(scope: string | undefined): Cache | undefined {
  if (!scope) return undefined;
  try {
    const value = JSON.parse(localStorage.getItem(prefix + scope) || 'null');
    if (!value || typeof value !== 'object' || !value.pages || typeof value.pages !== 'object' || Array.isArray(value.pages)) return undefined;
    return value as Cache;
  } catch { return undefined; }
}

export function sameSnapshot(a: unknown, b: unknown): boolean {
  return JSON.stringify(a) === JSON.stringify(b);
}

export function readShelfCache<T>(scope: string | undefined, key: string): T | undefined {
  const cache = load(scope);
  const value = key === 'groups' ? cache?.groups : cache?.pages[key];
  if (key === 'groups') return Array.isArray(value) && value.every(item => item && typeof item.id === 'number' && typeof item.name === 'string') ? value as T : undefined;
  if (!value || typeof value !== 'object') return undefined;
  const page = value as Record<string, unknown>;
  return Array.isArray(page.items) && page.items.every(item => item && typeof item.id === 'string' && typeof item.name === 'string' && typeof item.origin === 'string') &&
    typeof page.total === 'number' && typeof page.page === 'number' && typeof page.pageSize === 'number' ? value as T : undefined;
}

export function writeShelfCache(scope: string | undefined, key: string, value: unknown): void {
  if (!scope) return;
  try {
    const cache = load(scope) || { pages: {} };
    const previous = key === 'groups' ? cache.groups : cache.pages[key];
    if (sameSnapshot(previous, value)) return;
    if (key === 'groups') cache.groups = value;
    else {
      delete cache.pages[key];
      cache.pages[key] = value;
      const keys = Object.keys(cache.pages);
      while (keys.length > maxPages) delete cache.pages[keys.shift()!];
    }
    localStorage.setItem(prefix + scope, JSON.stringify(cache));
  } catch { /* Storage is optional; online reading remains available. */ }
}
