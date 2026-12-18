/** Returns the next text window before crossing a chapter boundary. */
export function adjacentWindow(chapter: { windowStart: number; text: string; chapterLength: number }, direction: number): number | undefined {
  if (direction > 0) {
    const end = chapter.windowStart + chapter.text.length;
    return end < chapter.chapterLength && end > chapter.windowStart ? end : undefined;
  }
  return chapter.windowStart > 0 ? chapter.windowStart - 1 : undefined;
}
