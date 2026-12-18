export function uploadKind(fileName: string, selected: string): string {
  if (selected === 'SHELF') return 'SHELF';
  const name = fileName.toLowerCase();
  if (name.endsWith('.lgsb')) return 'SOURCES';
  if (name.endsWith('.lgrb')) return selected === 'READING_DATA' ? 'READING_DATA' : 'BOOK';
  return 'ORIGINAL';
}
