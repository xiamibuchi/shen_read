// Local visual preview with isolated example data; no Android connection or persistent writes.
import { createServer } from 'node:http';
import { readFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import { createRequire } from 'node:module';
import { resolve, sep } from 'node:path';
import { shenread } from '../../web/src/generated/lan.js';

const require = createRequire(new URL('../../web/package.json', import.meta.url));
const { WebSocketServer } = require('ws');
const proto = shenread.lan.v1;
const assets = fileURLToPath(new URL('../../core/lan/build/generated/webAssets/lan-web/', import.meta.url));
const progressSessions = new Map();
const port = 18766;
const host = process.env.SHENREAD_PREVIEW_HOST || '127.0.0.1';
const books = [
  { id: 'preview-txt', name: '山间来信（示例 TXT）', author: '界面预览', origin: 'loc_book', readable: true },
  { id: 'preview-epub', name: '沿河慢行（示例 EPUB）', author: '界面预览', origin: 'loc_book:epub', readable: true },
  { id: 'preview-3', name: '海边来信', author: '示例作者', origin: 'loc_book', readable: true, groupId: 1 },
  { id: 'preview-4', name: '安静的山', author: '示例作者', origin: 'loc_book', readable: true, groupId: 1 },
  { id: 'preview-5', name: '暮色', author: '示例作者', origin: 'loc_book', readable: true, groupId: 2 },
];
const groups = [{ id: 1, name: '散文随笔' }, { id: 2, name: '小说' }, { id: 3, name: '待读书单' }];
const titles = ['第一章 · 清晨', '第二章 · 途中', '第三章 · 灯下'];
const paragraph = '天还没有完全亮，山脚下的小路已经醒了。晨雾贴着溪水缓缓移动，远处有人推开木门。';
function respond(response, type, value, status = 200) {
  response.writeHead(status, { 'Content-Type': 'application/x-protobuf', 'Cache-Control': 'no-store' });
  response.end(Buffer.from(type.encode(type.fromObject(value)).finish()));
}
const server = createServer(async (request, response) => {
  try {
    const url = new URL(request.url, `http://127.0.0.1:${port}`);
    if (url.pathname.startsWith('/api/')) {
      if (url.pathname === '/api/v1/auth/restore') return respond(response, proto.RestoreResponse, { restored: true });
      if (/^\/api\/v1\/library\/[^/]+\/progress\/open$/.test(url.pathname)) {
        const chunks = []; for await (const chunk of request) chunks.push(chunk);
        const body = proto.OpenProgressRequest.decode(Buffer.concat(chunks));
        const state = progressSessions.get(body.sessionId) || { sessionId: body.sessionId, sequence: 0, status: 'READY', choices: [], history: [], message: '演示接续状态' };
        progressSessions.set(body.sessionId, state);
        return respond(response, proto.WebProgressState, state);
      }
      if (/^\/api\/v1\/library\/[^/]+\/progress$/.test(url.pathname) && request.method === 'GET') return respond(response, proto.WebProgressState,
        progressSessions.get(url.searchParams.get('sessionId')) || { sessionId: url.searchParams.get('sessionId') || '', sequence: 0, status: 'READY', choices: [], history: [] });
      if (/^\/api\/v1\/library\/[^/]+\/progress$/.test(url.pathname) && request.method === 'POST') {
        const chunks = []; for await (const chunk of request) chunks.push(chunk);
        const body = proto.WebProgressUpdate.decode(Buffer.concat(chunks));
        const locator = { chapterIndex: body.chapter, offsetInChapter: body.offset, revision: body.revision };
        const state = { sessionId: body.sessionId, sequence: Number(body.sequence), status: 'SAVED', current: locator, saved: locator, choices: [], history: [], message: '仅保存在演示服务内存中' };
        progressSessions.set(body.sessionId, state); return respond(response, proto.WebProgressState, state);
      }
      if (url.pathname === '/api/v1/library/epub/manifest') return respond(response, proto.EpubManifest, {
        bookId: 'preview-epub', revision: 'preview',
        readingOrder: titles.map((title, index) => ({ href: `OPS/chapter-${index}.xhtml`, title, index })),
        resources: titles.map((_, index) => ({ href: `OPS/chapter-${index}.xhtml`, mediaType: 'application/xhtml+xml' })),
        maxResourceBytes: 8388608, maxChapterBytes: 4194304,
      });
      if (url.pathname === '/api/v1/library/epub/resource' && request.method === 'POST') {
        const chunks = []; for await (const chunk of request) chunks.push(chunk);
        const body = proto.EpubResourceRequest.decode(Buffer.concat(chunks));
        const index = titles.findIndex((_, i) => body.href === `OPS/chapter-${i}.xhtml`);
        if (index < 0) return respond(response, proto.ErrorResponse, { error: '未找到示例资源' }, 404);
        const paragraphs = [titles[index], ...Array.from({ length: 24 }, () => paragraph)];
        response.writeHead(200, { 'Content-Type': 'application/octet-stream', 'X-Shenread-Media-Type': 'application/xhtml+xml' });
        return response.end(`<?xml version="1.0"?><html xmlns="http://www.w3.org/1999/xhtml"><head><title>${titles[index]}</title><style>p{margin:0 0 1em}</style></head><body>${paragraphs.map(t => `<p>${t}</p>`).join('')}</body></html>`);
      }
      if (url.pathname === '/api/v1/library/notes' && request.method === 'GET') return respond(response, proto.ReadingNotes, { items: [], bookVersion: 'preview' });
      if (url.pathname === '/api/v1/library/search' && request.method === 'GET') return respond(response, proto.BookSearchResult, { hits: [], scannedChapters: 3, totalChapters: 3, cachedChapters: 3, finished: true });
      if (request.method !== 'GET') {
        request.resume();
        return respond(response, proto.ErrorResponse, { error: '演示页面不执行修改或保存。' }, 409);
      }
      if (url.pathname === '/api/v1/library/session') return respond(response, proto.LibrarySession,
        { device: '示例浏览器', host: '演示数据', hostId: 'preview-host-v2', id: 'preview-browser' });
      if (url.pathname === '/api/v1/library/books') {
        const group = Number(url.searchParams.get('group') || 0);
        const query = (url.searchParams.get('q') || '').trim().toLowerCase();
        const sort = url.searchParams.get('sort');
        const filtered = books.filter(book => (group === 0 || (group === -1 ? !book.groupId : book.groupId === group)) && `${book.name} ${book.author}`.toLowerCase().includes(query));
        if (sort === 'name' || sort === 'author') filtered.sort((a, b) => a[sort].localeCompare(b[sort], 'zh-CN'));
        const page = Math.max(0, Number(url.searchParams.get('page') || 0));
        const pageSize = Math.max(1, Math.min(200, Number(url.searchParams.get('pageSize') || 30)));
        return respond(response, proto.LibraryBookPage, { items: filtered.slice(page * pageSize, (page + 1) * pageSize), total: filtered.length, page, pageSize });
      }
      if (url.pathname === '/api/v1/library/groups') return respond(response, proto.LibraryGroupList, { items: groups });
      if (url.pathname === '/api/v1/sources') return respond(response, proto.SourcePage, { items: [], total: 0, pageSize: 30 });
      if (url.pathname === '/api/v1/transfers') return respond(response, proto.TransferTaskList, { tasks: [] });
      if (url.pathname === '/api/v1/devices') return respond(response, proto.DeviceList, { items: [] });
      if (url.pathname === '/api/v1/capabilities') return respond(response, proto.Capabilities,
        { limits: { chunkBytes: 1048576, transferBytes: 2147483648, stagingBytes: 4294967296 } });
      if (url.pathname === '/api/v1/library/read') {
        const book = books.find(item => item.id === url.searchParams.get('id'));
        const index = Number(url.searchParams.get('chapter') || 0);
        if (!book || !Number.isInteger(index) || index < 0 || index >= titles.length) {
          return respond(response, proto.ErrorResponse, { error: '未找到示例章节' }, 404);
        }
        const text = [titles[index], ...Array.from({ length: 24 }, () => paragraph)].join('\n');
        return respond(response, proto.ReadingChapter, { book, format: 'txt', chapters: titles.map((title, i) => ({ index: i, title })),
          index, text, revision: 'preview', windowStart: 0, chapterLength: text.length, resumeOffset: 0,
          ...(book.id === 'preview-epub' ? {
            epubHref: `OPS/chapter-${index}.xhtml`,
            spans: text.split('\n').map((line, i, lines) => {
              const start = lines.slice(0, i).reduce((n, t) => n + t.length + 1, 0);
              return { start, end: start + line.length, location: { href: `OPS/chapter-${index}.xhtml`, cssSelector: `body > p:nth-child(${i + 1})` } };
            }),
          } : {}),
        });
      }
      return respond(response, proto.ErrorResponse, { error: '演示页面未提供此功能。' }, 404);
    }
    const relative = url.pathname === '/' ? 'index.html' : url.pathname.slice(1);
    if (!/^[A-Za-z0-9_./-]+$/.test(relative) || relative.includes('..')) { response.writeHead(404); return response.end(); }
    const target = resolve(assets, relative);
    if (!target.startsWith(resolve(assets) + sep)) { response.writeHead(404); return response.end(); }
    const bytes = await readFile(target);
    const types = { html: 'text/html', js: 'text/javascript', css: 'text/css', txt: 'text/plain' };
    response.writeHead(200, { 'Content-Type': (types[relative.split('.').at(-1)] || 'application/octet-stream') + '; charset=utf-8', 'Cache-Control': 'no-store' });
    response.end(bytes);
  } catch (error) {
    response.writeHead(error.code === 'ENOENT' ? 404 : 500);
    response.end('预览资源暂不可用，请先构建网页：corepack pnpm --filter shenread-web build');
  }
});
const sockets = new WebSocketServer({ server });
sockets.on('connection', socket => socket.on('message', () => socket.send(proto.EventBatch.encode({ cursor: 'preview:0', reset: false, changes: [] }).finish())));
server.listen(port, host, () => console.log(`神羊阅读演示预览（不连接手机）：http://${host}:${port}`));
server.on('error', error => { console.error(error.message); process.exitCode = 1; });
