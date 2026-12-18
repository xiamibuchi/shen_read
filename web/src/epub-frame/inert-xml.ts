import { DOMParser as VirtualParser, XMLSerializer as VirtualSerializer } from '@xmldom/xmldom';

export const forbiddenTags = ['script', 'iframe', 'object', 'embed', 'form', 'input', 'button', 'textarea', 'select', 'base', 'meta',
  'audio', 'video', 'source', 'track', 'template', 'foreignObject', 'animate', 'set', 'animateTransform', 'animateMotion'];
export const resourceAttrs = ['src', 'href', 'xlink:href', 'srcset', 'poster', 'background', 'action', 'formaction', 'ping', 'manifest'];
const paintAttrs = ['fill', 'stroke', 'filter', 'clip-path', 'mask', 'marker-start', 'marker-mid', 'marker-end', 'cursor'];
export type InertAttributes = { source?: string; style?: string; stylesheet?: string; paints: [string, string][] };

/** A pure-JS XML DOM has no browsing context, resource loader or event dispatch. No author
 * markup reaches the browser's XML/HTML parser until handlers and fetch-capable fields are gone. */
export function prepareInertXml(source: string) {
  const parsed = new VirtualParser({ onError: () => { throw new Error('EPUB XHTML 结构无效'); } }).parseFromString(source, 'application/xhtml+xml');
  const nodes = Array.from(parsed.getElementsByTagName('*'));
  if (nodes.length > 20_000) throw new Error('EPUB 章节结构过大');
  const attributes = new Map<string, InertAttributes>();
  for (const node of nodes) {
    if (forbiddenTags.some(tag => tag.toLowerCase() === node.localName?.toLowerCase())) {
      // Keep one neutral sibling until original nth-child coordinates have been established.
      // No script/iframe/object node is ever instantiated by the browser parser.
      node.parentNode?.replaceChild(parsed.createElementNS(node.namespaceURI, 'shenread-inert-placeholder'), node);
      continue;
    }
    const attrs = Array.from(node.attributes);
    const get = (name: string) => attrs.find(attribute => attribute.name.toLowerCase() === name)?.value;
    const saved: InertAttributes = { source: get('src') || get('href') || get('xlink:href'), style: get('style'),
      stylesheet: node.localName?.toLowerCase() === 'style' ? node.textContent || '' : undefined,
      paints: attrs.filter(attribute => paintAttrs.includes(attribute.name.toLowerCase())).map(attribute => [attribute.name.toLowerCase(), attribute.value]) };
    for (const attribute of attrs) {
      const name = attribute.name.toLowerCase(); const local = attribute.localName?.toLowerCase() || name;
      if (name.startsWith('data-') || name.startsWith('on') || local.startsWith('on') || name === 'xml:base' || name === 'style' || resourceAttrs.includes(name) || paintAttrs.includes(name)) node.removeAttribute(attribute.name);
    }
    if (saved.stylesheet !== undefined) node.textContent = '';
    if (saved.source || saved.style || saved.stylesheet !== undefined || saved.paints.length) {
      const id = String(attributes.size); attributes.set(id, saved); node.setAttribute('data-shenread-resource', id);
    }
  }
  if (parsed.doctype) parsed.removeChild(parsed.doctype);
  return { xml: new VirtualSerializer().serializeToString(parsed), attributes };
}
