/** Visible reading area between the fixed title and chapter/tool bars. */
export function readingViewport(): { top: number; bottom: number; height: number } {
  const top = document.querySelector('.reader-topbar')?.getBoundingClientRect().bottom || 0;
  const bottom = document.querySelector('.reader-footer')?.getBoundingClientRect().top ?? window.innerHeight;
  return { top, bottom, height: Math.max(1, bottom - top) };
}
