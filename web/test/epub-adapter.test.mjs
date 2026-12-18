import { test } from 'node:test';
import assert from 'node:assert/strict';
import { build } from 'esbuild';
import { JSDOM } from 'jsdom';

const dom = new JSDOM('<!doctype html><html><body></body></html>', { url: 'https://test.invalid/' });
for (const name of ['window', 'document', 'DOMParser', 'XMLSerializer', 'Node', 'Element', 'HTMLElement', 'NodeFilter']) globalThis[name] = name === 'window' ? dom.window : name === 'document' ? dom.window.document : dom.window[name];
const bundle = async entry => {
  const result = await build({ entryPoints: [entry], bundle: true, write: false, format: 'esm', platform: 'browser', target: 'es2022' });
  return import(`data:text/javascript;base64,${Buffer.from(result.outputFiles[0].text).toString('base64')}`);
};
const { sanitizeCss } = await bundle('src/epub-frame/css.ts');
const { resolvePublicationHref } = await bundle('src/epub-frame/urls.ts');
const { PublicationDocument } = await bundle('src/epub-frame/document.ts');

test('publication URL normalization accepts packaged relatives and rejects network, encoded traversal and root escape', () => {
  assert.deepEqual(resolvePublicationHref('OPS/Text/one.xhtml', '../Styles/main.css'), { href: 'OPS/Styles/main.css', fragment: '' });
  assert.deepEqual(resolvePublicationHref('OPS/Text/one.xhtml', '#note'), { href: 'OPS/Text/one.xhtml', fragment: '#note' });
  for (const reference of ['https://attacker.invalid/a', '//attacker.invalid/a', '../../../outside.css', '%2e%2e/%2e%2e/%2e%2e/a', '%252e%252e/a', 'javascript:alert(1)', '/api/v1/library/books', 'a?secret=x', '..\\a']) assert.equal(resolvePublicationHref('OPS/Text/one.xhtml', reference), undefined, reference);
});

test('CSS AST rewrites imports, fonts and escaped URLs while preserving media, ruby and layout declarations', async () => {
  const calls = [];
  const css = await sanitizeCss('@import "theme.css" screen; @font-face{font-family:Book;src:url("../Fonts/book.woff2")} @media(min-width:20em){p{background:url(../Images/a.png);ruby-position:over;line-height:1.8}}', 'OPS/Styles/main.css', async (url, base, kind) => { calls.push({ url, base, kind }); return 'blob:opaque/' + calls.length; });
  assert.equal(calls.length, 3); assert.equal(calls[0].kind, 'css');
  assert.match(css, /blob:opaque\/1/); assert.match(css, /@font-face/); assert.match(css, /ruby-position:over/); assert.match(css, /@media/);
  assert.doesNotMatch(css, /theme\.css|book\.woff2|Images/);
});

test('unsupported and hidden CSS network syntax fails closed instead of bypassing URL resolver', async () => {
  const resolve = async reference => reference.startsWith('https:') ? undefined : 'blob:opaque/safe';
  const css = await sanitizeCss('p{background:url(https://attacker.invalid/a);-moz-binding:url(x);behavior:url(x)}', 'main.css', resolve);
  assert.doesNotMatch(css, /attacker|binding|behavior/); assert.match(css, /about:blank/);
  await assert.rejects(sanitizeCss('p{width:expression(alert(1))}', 'main.css', resolve));
  await assert.rejects(sanitizeCss('p{broken:???}', 'main.css', resolve));
  await assert.rejects(sanitizeCss('p{background:u\\72l(https://attacker.invalid/a)}', 'main.css', resolve));
});

function fixture(xhtml, extras = {}) {
  const href = 'OPS/Text/chapter.xhtml'; const text = '正文😀注音';
  const resources = new Map([[href, { value: xhtml, mediaType: 'application/xhtml+xml' }], ...Object.entries(extras)]);
  const config = { href, text, spans: [{ start: 0, end: text.length, location: { href, cssSelector: 'body > p' } }], manifest: { bookId: 'book', revision: 'revision', readingOrder: [{ href, title: '章', index: 0 }], resources: [...resources].map(([href, item]) => ({ href, mediaType: item.mediaType })), maxResourceBytes: 8 * 1024 * 1024, maxChapterBytes: 4 * 1024 * 1024 } };
  const calls = [];
  const publication = new PublicationDocument(config, async href => { calls.push(href); const item = resources.get(href); if (!item) throw new Error('not in manifest'); return { bytes: new TextEncoder().encode(item.value).buffer, mediaType: item.mediaType }; });
  return { publication, config, calls };
}
const page = body => `<?xml version="1.0"?><html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>书</title></head><body>${body}</body></html>`;

test('DOMPurify preserves math, SVG, ruby and internal note semantics while deleting executable author content', async () => {
  const { publication, calls } = fixture(page('<p>正文😀注音</p><ruby>汉<rt>hàn</rt></ruby><math xmlns="http://www.w3.org/1998/Math/MathML"><msup><mi>x</mi><mn>2</mn></msup></math><svg xmlns="http://www.w3.org/2000/svg" onload="alert(1)"><circle cx="5" cy="5" r="4"/><script>alert(2)</script><foreignObject><iframe src="https://evil.invalid"/></foreignObject></svg><a href="#note" epub:type="noteref">注</a><aside id="note">注释</aside><script>fetch("/api")</script><img src="https://evil.invalid/tracker"/><form action="/api"><input autofocus="autofocus"/></form>'));
  try {
    const html = await publication.render();
    assert.match(html.body, /<ruby/); assert.match(html.body, /<rt/); assert.match(html.body, /<math/); assert.match(html.body, /<circle/);
    assert.match(html.body, /data-shenread-link="OPS\/Text\/chapter.xhtml#note"/);
    assert.match(html.body, /data-shenread-block="0"/);
    assert.doesNotMatch(html.body, /script|iframe|foreignObject|onload|evil.invalid|<form|<input/);
    assert.deepEqual(calls, ['OPS/Text/chapter.xhtml']);
  } finally { publication.close(); }
});

test('neither browser XML nor HTML parser receives author handlers, active nodes, resource URLs or style text', async () => {
  const parse = dom.window.DOMParser.prototype.parseFromString;
  const htmlInputs = [];
  dom.window.DOMParser.prototype.parseFromString = function (input, type) {
    htmlInputs.push(String(input));
    return parse.call(this, input, type);
  };
  const { publication } = fixture(page('<p onclick="alert(1)" style="background:url(https://evil.invalid/style)">正文😀注音</p><style>@import "https://evil.invalid/css";</style><img src="https://evil.invalid/img" onerror="alert(2)"/><svg xmlns="http://www.w3.org/2000/svg" onload="alert(3)"><circle r="4"/></svg>'));
  try {
    await publication.render();
    assert.ok(htmlInputs.length > 0);
    for (const input of htmlInputs) assert.doesNotMatch(input, /onclick|onerror|onload|evil\.invalid|@import|background:url|<script|<iframe|<object/i);
  } finally { publication.close(); dom.window.DOMParser.prototype.parseFromString = parse; }
});

test('external packaged stylesheets and nested imports are brokered and cycles terminate', async () => {
  const xhtml = page('<p>正文😀注音</p>').replace('<title>书</title>', '<link rel="stylesheet" href="../Styles/main.css"/>');
  const { publication, calls } = fixture(xhtml, {
    'OPS/Styles/main.css': { mediaType: 'text/css', value: '@import "second.css";p{font-weight:700}' },
    'OPS/Styles/second.css': { mediaType: 'text/css', value: '@import "main.css";p{font-style:italic}' },
  });
  try {
    const html = await publication.render();
    assert.match(html.head, /rel="stylesheet"/); assert.match(html.head, /href="blob:/);
    assert.deepEqual(calls, ['OPS/Text/chapter.xhtml', 'OPS/Styles/main.css', 'OPS/Styles/second.css']);
  } finally { publication.close(); }
});

test('forged author coordinates and mismatched canonical text never create exact anchors', async () => {
  const { publication } = fixture(page('<p DATA-shenread-block="0" data-web-offset="0">完全不同原文</p>'));
  try { const html = await publication.render(); assert.doesNotMatch(html.body, /data-shenread-block|data-web-offset/); }
  finally { publication.close(); }
});

test('original nth-child coordinates are proven before active sibling removal', async () => {
  const { publication, config } = fixture(page('<script>untrusted()</script><p>正文😀注音</p>'));
  config.spans[0].location.cssSelector = 'body > p:nth-child(2)';
  try { const html = await publication.render(); assert.match(html.body, /data-shenread-block="0"/); assert.doesNotMatch(html.body, /script/); }
  finally { publication.close(); }
});

test('verified selection retains UTF-16 coordinates across non-BMP characters', async () => {
  const { publication, config } = fixture(page('<p>正文😀注音</p>'));
  try {
    const html = await publication.render(); document.body.innerHTML = html.body;
    const text = document.querySelector('p').firstChild; const range = document.createRange(); range.setStart(text, 2); range.setEnd(text, 4);
    const selection = window.getSelection(); selection.removeAllRanges(); selection.addRange(range);
    const target = publication.selection(selection);
    assert.equal(target.offset, 2); assert.equal(target.endOffset, 4); assert.equal(target.quote, '😀'); assert.equal(target.href, config.href);
  } finally { publication.close(); window.getSelection().removeAllRanges(); document.body.replaceChildren(); }
});

test('canonical positions map back inside a long paragraph without persisting screen pages', async () => {
  const { publication } = fixture(page('<p>正文😀注音</p>'));
  try {
    const html = await publication.render(); document.body.innerHTML = html.body;
    const target = publication.domPoint(4);
    assert.ok(target); assert.equal(target.node.data.slice(target.offset), '注音');
    assert.equal(publication.offsetAt(target.node, target.offset).offset, 4);
  } finally { publication.close(); document.body.replaceChildren(); }
});

test('collapsed whitespace does not shift a selection onto adjacent canonical text', async () => {
  const { publication, config } = fixture(page('<p>正文  😀注音</p>'));
  config.text = '正文 😀注音'; config.spans[0].end = config.text.length;
  try {
    const html = await publication.render(); document.body.innerHTML = html.body;
    const node = document.querySelector('p').firstChild;
    const range = document.createRange(); range.setStart(node, 4); range.setEnd(node, 6);
    const selection = window.getSelection(); selection.removeAllRanges(); selection.addRange(range);
    const target = publication.selection(selection);
    assert.equal(target.offset, 3); assert.equal(target.quote, '😀');
  } finally { publication.close(); window.getSelection().removeAllRanges(); document.body.replaceChildren(); }
});
