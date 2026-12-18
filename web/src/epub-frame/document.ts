import createDOMPurify from 'dompurify';
import { sanitizeCss } from './css';
import { resolvePublicationHref } from './urls';
import { imageSize } from 'image-size';
import { forbiddenTags, resourceAttrs, prepareInertXml } from './inert-xml';
import type { EpubManifest, EpubSelection } from '../types';

export type FrameSpan = { start: number; end: number; location: { href: string; cssSelector?: string; highlight?: string } };
export type FrameDocument = { href: string; text: string; spans: FrameSpan[]; manifest: EpubManifest };
export type ResourceRead = (href: string) => Promise<{ bytes: ArrayBuffer; mediaType: string }>;
const purifier = createDOMPurify(window);
const normalize = (text: string) => text.replace(/\s+/gu, ' ').trim();

export class PublicationDocument {
  private manifest: Map<string, string>;
  private urls = new Map<string, Promise<string | undefined>>();
  private loading = new Set<string>();
  private blobs = new Set<string>();
  private count = 0; private bytes = 0;
  private anchors = new Map<string, FrameSpan>();
  private closed = false;
  constructor(private config: FrameDocument, private read: ResourceRead) { this.manifest = new Map(config.manifest.resources.map(item => [item.href, item.mediaType])); }
  close() { this.closed = true; this.blobs.forEach(URL.revokeObjectURL); this.blobs.clear(); }
  private blob(bytes: BlobPart, type: string) { if (this.closed) throw new Error('章节已关闭'); const href = URL.createObjectURL(new Blob([bytes], { type })); this.blobs.add(href); return href; }
  private async resource(href: string) {
    if (++this.count > 128 || this.bytes > 32 * 1024 * 1024) throw new Error('当前章资源超过读取限制');
    const result = await this.read(href); this.bytes += result.bytes.byteLength;
    if (this.bytes > 32 * 1024 * 1024 || result.bytes.byteLength > this.config.manifest.maxResourceBytes || result.mediaType !== this.manifest.get(href)) throw new Error('EPUB 资源声明或大小无效');
    return result;
  }
  private resolve = async (reference: string, base: string, kind: 'css' | 'asset', depth: number): Promise<string | undefined> => {
    const resolved = resolvePublicationHref(base, reference); if (!resolved || depth > 8) return undefined;
    if (reference.startsWith('#')) return reference;
    const type = this.manifest.get(resolved.href); if (!type) return undefined;
    if (kind === 'css' && type !== 'text/css' || kind === 'asset' && !type.startsWith('image/') && !type.includes('font') && !type.startsWith('font/')) return undefined;
    const key = kind + ':' + resolved.href;
    if (this.loading.has(key)) return undefined;
    if (!this.urls.has(key)) {
      this.loading.add(key);
      // Publish the promise before resolving descendants; cyclic CSS imports are removed by ancestry.
      this.urls.set(key, (async () => {
        const result = await this.resource(resolved.href);
        if (type === 'text/css') {
          const css = await sanitizeCss(new TextDecoder().decode(result.bytes), resolved.href, async (url, childBase, childKind, childDepth) => {
            const child = resolvePublicationHref(childBase, url);
            if (childKind === 'css' && child && this.loading.has('css:' + child.href)) return undefined;
            return this.resolve(url, childBase, childKind, childDepth);
          }, false, depth);
          return this.blob(css, 'text/css');
        }
        if (type === 'image/svg+xml') {
          const svg = await this.sanitize(new TextDecoder().decode(result.bytes), resolved.href, false);
          const root = svg.localName === 'svg' ? svg : svg.querySelector('svg');
          if (!root) return undefined;
          return this.blob(new XMLSerializer().serializeToString(root), 'image/svg+xml');
        }
        if (type.startsWith('image/')) await this.checkImage(result.bytes, type);
        return this.blob(result.bytes, type);
      })().catch(() => undefined).finally(() => this.loading.delete(key)));
    }
    const value = await this.urls.get(key); return value ? value + resolved.fragment : undefined;
  };
  private async checkImage(bytes: ArrayBuffer, _type: string) {
    // Header parsing bounds pixels before the browser allocates a decoded bitmap.
    const dimensions = imageSize(new Uint8Array(bytes));
    if (dimensions.width > 8192 || dimensions.height > 8192 || dimensions.width * dimensions.height > 24_000_000) throw new Error('插图尺寸过大');
  }
  async render(href = this.config.href, annotate = true): Promise<{ head: string; body: string; bodyAttributes: [string, string][]; htmlAttributes: [string, string][] }> {
    const result = await this.resource(href); if (!['application/xhtml+xml', 'text/html'].includes(result.mediaType)) throw new Error('资源不是 EPUB 正文');
    if (result.bytes.byteLength > this.config.manifest.maxChapterBytes) throw new Error('EPUB 章节过大');
    const safe = await this.sanitize(new TextDecoder().decode(result.bytes), href, annotate);
    const body = safe.querySelector('body');
    return { head: safe.querySelector('head')?.innerHTML || '', body: body?.innerHTML || safe.innerHTML,
      bodyAttributes: [...(body?.attributes || [])].map(item => [item.name, item.value]),
      htmlAttributes: [...safe.attributes].map(item => [item.name, item.value]) };
  }
  private async sanitize(source: string, href: string, annotate: boolean): Promise<Element> {
    const { xml, attributes } = prepareInertXml(source);
    const original = new DOMParser().parseFromString(xml, 'application/xhtml+xml');
    if (original.querySelector('parsererror')) throw new Error('EPUB XHTML 结构无效');
    const nodes = [...original.querySelectorAll('*')]; if (nodes.length > 20_000) throw new Error('EPUB 章节结构过大');
    const repeated = new Set<Element>();
    if (annotate) for (const span of this.config.spans) {
      try {
        if (!span.location.cssSelector) continue;
        const candidates = original.querySelectorAll(span.location.cssSelector); if (candidates.length !== 1) continue;
        const node = candidates[0]; const quote = this.config.text.slice(span.start, span.end);
        if (normalize(node.textContent || '') !== normalize(quote)) continue;
        if (node.hasAttribute('data-shenread-block') || repeated.has(node)) { repeated.add(node); node.removeAttribute('data-shenread-block'); continue; }
        const id = String(this.anchors.size); this.anchors.set(id, span); node.setAttribute('data-shenread-block', id);
      } catch { /* Unsupported original selectors cannot manufacture a precise web coordinate. */ }
    }
    // Annotate against the original sibling order first. Remove active XML elements before
    // HTML reparsing so self-closing raw-text tags cannot consume following safe paragraphs.
    nodes.filter(node => node.localName === 'shenread-inert-placeholder').forEach(node => node.remove());
    const safe = purifier.sanitize(original.documentElement.outerHTML, { WHOLE_DOCUMENT: true, RETURN_DOM: true,
      USE_PROFILES: { html: true, svg: true, mathMl: true }, FORBID_TAGS: forbiddenTags,
      ADD_TAGS: ['link'], ADD_ATTR: ['data-shenread-block', 'data-shenread-resource', 'epub:type', 'rel'], ALLOW_DATA_ATTR: false, SANITIZE_DOM: true }) as HTMLElement;
    for (const node of [safe, ...safe.querySelectorAll('*')]) {
      const saved = attributes.get(node.getAttribute('data-shenread-resource') || '');
      node.removeAttribute('data-shenread-resource');
      const anchored = node.getAttribute('data-shenread-block');
      if (anchored && normalize(node.textContent || '') !== normalize(this.config.text.slice(this.anchors.get(anchored)?.start, this.anchors.get(anchored)?.end))) node.removeAttribute('data-shenread-block');
      const tag = node.localName.toLowerCase();
      if (tag === 'style') {
        try { node.textContent = await sanitizeCss(saved?.stylesheet || '', href, this.resolve); } catch { node.remove(); }
        continue;
      }
      if (saved?.style) { try { node.setAttribute('style', await sanitizeCss(saved.style, href, this.resolve, true)); } catch { node.removeAttribute('style'); } }
      const source = saved?.source;
      resourceAttrs.forEach(attribute => node.removeAttribute(attribute));
      if (tag === 'link') {
        if (node.getAttribute('rel')?.toLowerCase() === 'stylesheet' && source) {
          const asset = await this.resolve(source, href, 'css', 0);
          if (asset) { node.setAttribute('href', asset); node.setAttribute('rel', 'stylesheet'); } else node.remove();
        } else node.remove();
      } else if ((tag === 'a' || tag === 'area') && source) {
        const target = resolvePublicationHref(href, source);
        if (target && this.manifest.has(target.href)) { node.setAttribute('href', '#'); node.setAttribute('data-shenread-link', target.href + target.fragment); }
      } else if (['img', 'image', 'use', 'feimage'].includes(tag) && source) {
        const asset = await this.resolve(source, href, 'asset', 0);
        if (asset) node.setAttribute(tag === 'img' ? 'src' : 'href', asset);
      }
      // SVG presentation attributes can contain URL functions even without a style attribute.
      for (const [name, value] of saved?.paints || []) {
        try { const css = await sanitizeCss(`${name}:${value}`, href, this.resolve, true); node.setAttribute(name, css.slice(css.indexOf(':') + 1)); }
        catch { node.removeAttribute(name); }
      }
      [...node.attributes].filter(attribute => attribute.name.toLowerCase().startsWith('on')).forEach(attribute => node.removeAttribute(attribute.name));
      node.removeAttribute('autofocus'); node.removeAttribute('tabindex'); node.removeAttribute('download'); node.removeAttribute('target');
    }
    return safe;
  }
  span(element: Element | null) { const id = element?.closest('[data-shenread-block]')?.getAttribute('data-shenread-block'); return id ? this.anchors.get(id) : undefined; }
  offsetAt(container: Node, offset: number) {
      const element = (container instanceof Element ? container : container.parentElement)?.closest('[data-shenread-block]');
      const span = this.span(element || null); if (!element || !span) return undefined;
      const before = document.createRange(); before.selectNodeContents(element); before.setEnd(container, offset);
      const whole = normalize(element.textContent || ''); const canonical = this.config.text.slice(span.start, span.end);
      if (whole !== normalize(canonical)) return undefined;
      const prefix = normalize(before.toString());
      // Prove an exact UTF-16 boundary against the canonical block, including collapsed whitespace.
      let length = 0; let boundary = 0; let space = true;
      for (let at = 0; at < canonical.length; at++) {
        const whitespace = /\s/u.test(canonical[at]);
        if (!whitespace || !space) length++;
        space = whitespace;
        if (length > prefix.length) break;
        boundary = at + 1;
      }
      if (/\s$/u.test(before.toString())) while (boundary < canonical.length && /\s/u.test(canonical[boundary])) boundary++;
      if (normalize(canonical.slice(0, boundary)) !== prefix) return undefined;
      return { offset: span.start + boundary, span, relative: boundary };
  }
  domPoint(offset: number): { node: Text; offset: number } | undefined {
    const element = [...document.querySelectorAll('[data-shenread-block]')].find(node => {
      const span = this.span(node); return span && offset >= span.start && offset <= span.end;
    });
    const span = this.span(element || null); if (!element || !span) return undefined;
    const canonical = this.config.text.slice(span.start, span.end);
    if (normalize(element.textContent || '') !== normalize(canonical)) return undefined;
    const length = normalize(canonical.slice(0, offset - span.start)).length;
    const walker = document.createTreeWalker(element, NodeFilter.SHOW_TEXT); let counted = 0; let space = true;
    while (walker.nextNode()) {
      const node = walker.currentNode as Text;
      for (let index = 0; index <= node.length; index++) {
        if (counted === length) return { node, offset: index };
        if (index === node.length) continue;
        const whitespace = /\s/u.test(node.data[index]); if (!whitespace || !space) counted++;
        space = whitespace;
      }
    }
    return undefined;
  }
  selection(selection: Selection | null): EpubSelection | undefined {
    if (!selection || selection.isCollapsed || !selection.rangeCount) return undefined;
    const range = selection.getRangeAt(0);
    const start = this.offsetAt(range.startContainer, range.startOffset); const end = this.offsetAt(range.endContainer, range.endOffset);
    if (!start || !end || end.offset <= start.offset || end.offset - start.offset > 4000) return undefined;
    const quote = this.config.text.slice(start.offset, end.offset);
    if (normalize(selection.toString()) !== normalize(quote)) return undefined;
    return { offset: start.offset, endOffset: end.offset, quote, href: this.config.href, cssSelector: start.span.location.cssSelector, textOffset: start.relative };
  }
}
