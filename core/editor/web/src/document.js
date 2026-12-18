export const CHUNK_SIZE = 32768;
export const MAX_LENGTH = 16 * 1024 * 1024;

/** Both bridge directions use bounded chunks and reject incomplete/out-of-order snapshots. */
export class DocumentTransfer {
  constructor() { this.reset(); }
  reset() { this.parts = []; this.length = 0; this.next = 0; }
  append(index, text) {
    if (index !== this.next || typeof text !== 'string' || text.length > CHUNK_SIZE ||
        this.length + text.length > MAX_LENGTH) throw new Error('文档传输中断或内容过大');
    this.parts.push(text); this.length += text.length; this.next++;
  }
  finish(length) {
    if (length !== this.length) throw new Error('文档传输长度不一致');
    return this.parts.join('');
  }
}

export function completionOptions(fields) {
  return fields.filter(field => typeof field.label === 'string').map(field => ({
    label: field.label, type: field.type || 'property', detail: field.detail || '',
    apply: field.apply || field.label,
  }));
}
