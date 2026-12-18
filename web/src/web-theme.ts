import { useEffect, useSyncExternalStore } from 'react';
import { readPreferences } from './reading-preferences';

export type WebTheme = 'system' | 'light' | 'dark';
const key = 'shenread-web-theme';
const listeners = new Set<() => void>();
let current: WebTheme | undefined;
function loadTheme(): WebTheme {
  try {
    const value = localStorage.getItem(key);
    if (value === 'system' || value === 'light' || value === 'dark') return value;
  } catch { /* The in-memory preference remains usable without storage. */ }
  return readPreferences().theme;
}
export function webTheme(): WebTheme { return current ??= loadTheme(); }
export function applyWebTheme(theme: WebTheme): void { document.documentElement.dataset.theme = theme; }
export function setWebTheme(theme: WebTheme): void {
  current = theme;
  try { localStorage.setItem(key, theme); } catch { /* Optional persistence. */ }
  listeners.forEach(listener => listener());
}
function changed(event: StorageEvent) {
  if (event.key !== key && event.key !== null) return;
  current = loadTheme(); listeners.forEach(listener => listener());
}
function subscribe(listener: () => void): () => void {
  if (!listeners.size) window.addEventListener('storage', changed);
  listeners.add(listener);
  return () => { listeners.delete(listener); if (!listeners.size) window.removeEventListener('storage', changed); };
}
export function useWebTheme() {
  const theme = useSyncExternalStore(subscribe, webTheme);
  useEffect(() => { applyWebTheme(theme); }, [theme]);
  return [theme, setWebTheme] as const;
}
