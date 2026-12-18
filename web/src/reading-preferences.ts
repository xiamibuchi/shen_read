export type ReadingPreferences = { fontSize: number; lineHeight: number; margin: number; theme: 'system' | 'light' | 'dark'; font: 'publication' | 'sans' | 'serif'; mode: 'scroll' | 'screen' };
const defaults: ReadingPreferences = { fontSize: 20, lineHeight: 1.85, margin: 1, theme: 'system', font: 'publication', mode: 'scroll' };
export function readPreferences(): ReadingPreferences {
  try {
    const data = JSON.parse(localStorage.getItem('shenread-web-reading') || '{}');
    return {
      fontSize: Number.isFinite(data.fontSize) ? Math.max(10, Math.min(40, data.fontSize)) : defaults.fontSize,
      lineHeight: Number.isFinite(data.lineHeight) ? Math.max(1.2, Math.min(2.6, data.lineHeight)) : defaults.lineHeight,
      margin: Number.isFinite(data.margin) && data.margin >= 0 && data.margin <= 4 ? data.margin : defaults.margin,
      theme: ['system', 'light', 'dark'].includes(data.theme) ? data.theme : defaults.theme,
      font: ['publication', 'serif', 'sans'].includes(data.font) ? data.font : defaults.font, mode: data.mode === 'screen' ? 'screen' : 'scroll',
    };
  } catch { return defaults; }
}
export function writePreferences(value: ReadingPreferences) {
  try { localStorage.setItem('shenread-web-reading', JSON.stringify(value)); } catch { /* Optional browser preference. */ }
}
