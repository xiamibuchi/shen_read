// App-owned EPUB packaging adapter. The unmodified MIT engine parses MOBI/KF8.
import { MOBI } from './vendor/mobi.js'

const MAX_TEXT = 16 * 1024 * 1024
const CHUNK = 48 * 1024
const MAX_SECTIONS = 2000
const blobs = new Map()
const assets = new Map()
const items = new Map()
const createURL = URL.createObjectURL.bind(URL)
URL.createObjectURL = blob => {
    const url = createURL(blob)
    blobs.set(url, blob)
    return url
}
const escapeXML = value => String(value ?? '').replace(/[&<>"']/g, char =>
    ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&apos;' })[char])
const requireOutput = result => { if (!result) throw new Error('转换写入失败或已取消') }
const write = async (path, blob, type) => {
    if (blob.size > 64 * 1024 * 1024) throw new Error('单个转换资源超过 64 MiB')
    requireOutput(MobiOutput.begin(path))
    for (let start = 0; start < blob.size; start += CHUNK) {
        const data = new Uint8Array(await blob.slice(start, start + CHUNK).arrayBuffer())
        requireOutput(MobiOutput.append(btoa(String.fromCharCode(...data))))
    }
    requireOutput(MobiOutput.end())
    if (type) items.set(path, type)
}
const writeText = (path, text, type) => write(path, new Blob([text]), type)
const imageType = async blob => {
    if (blob.type) return blob.type
    const bytes = new Uint8Array(await blob.slice(0, 16).arrayBuffer())
    if (bytes[0] === 0xff && bytes[1] === 0xd8) return 'image/jpeg'
    if (bytes[0] === 0x89 && bytes[1] === 0x50) return 'image/png'
    if (bytes[0] === 0x47 && bytes[1] === 0x49) return 'image/gif'
    if (bytes[0] === 0x52 && bytes[8] === 0x57) return 'image/webp'
    return 'application/octet-stream'
}
const rewriteBlobs = async text => {
    const urls = [...new Set(text.match(/blob:[a-zA-Z0-9:./_-]+/g) ?? [])]
    for (const url of urls) text = text.split(url).join(await exportAsset(url))
    return text
}
const exportAsset = async url => {
    if (assets.has(url)) return assets.get(url)
    const blob = blobs.get(url)
    if (!blob) throw new Error('转换资源不存在')
    const type = await imageType(blob)
    const extension = ({ 'image/png': 'png', 'image/jpeg': 'jpg', 'image/gif': 'gif',
        'image/webp': 'webp', 'image/svg+xml': 'svg', 'text/css': 'css',
        'font/woff': 'woff', 'font/woff2': 'woff2', 'font/ttf': 'ttf', 'font/otf': 'otf' })[type] ?? 'bin'
    const path = 'asset-' + assets.size + '.' + extension
    assets.set(url, path)
    if (type === 'text/css' || type === 'image/svg+xml')
        await writeText(path, await rewriteBlobs(await blob.text()), type)
    else await write(path, blob, type)
    return path
}
const sanitize = doc => {
    doc.querySelectorAll('script,iframe,object,embed,base,form,meta[http-equiv]').forEach(node => node.remove())
    for (const node of doc.querySelectorAll('*')) {
        for (const attr of [...node.attributes]) {
            if (/^on/i.test(attr.name) || /^(?:javascript|vbscript):/i.test(attr.value.trim()))
                node.removeAttribute(attr.name)
        }
        if (node.localName.includes(':') && !node.namespaceURI?.includes('svg')) {
            const span = doc.createElement('span')
            span.append(...node.childNodes)
            node.replaceWith(span)
        }
    }
}

async function convert() {
    if (typeof DecompressionStream !== 'function')
        throw new Error('请更新 Android System WebView 后再导入 MOBI')
    const size = Number(await (await fetch('size')).text())
    const file = { size, slice(start = 0, end = size) {
        return { arrayBuffer: async () => {
            const result = await fetch('range?start=' + start + '&end=' + end)
            if (!result.ok) throw new Error('MOBI 记录读取失败或超过限额')
            return result.arrayBuffer()
        } }
    } }
    const engine = new MOBI({ unzlib: async data => new Response(
        new Blob([data]).stream().pipeThrough(new DecompressionStream('deflate'))).arrayBuffer() })
    const loadText = engine.loadText.bind(engine)
    const loaded = new Set()
    let textBytes = 0
    let textBudget = 128 * 1024 * 1024
    engine.loadText = async index => {
        const result = await loadText(index)
        if (!loaded.has(index)) { loaded.add(index); textBytes += result.byteLength }
        if (textBytes > textBudget) throw new Error('解压后的 Kindle 内容超过限额')
        return result
    }
    await engine.open(file, { metadataOnly: true })
    const first = await engine.loadText(0)
    if (new TextDecoder().decode(first.subarray(0, 4)) === '%MOP') {
        requireOutput(MobiOutput.selectFormat('pdf'))
        await printReplica(engine, first)
        return
    }
    const header = await engine.loadRecord(0)
    if (new DataView(header).getUint32(4) > MAX_TEXT || textBytes > MAX_TEXT)
        throw new Error('MOBI 正文超过 16 MiB，请使用分卷文件')
    textBudget = MAX_TEXT
    requireOutput(MobiOutput.selectFormat('epub'))
    const book = await engine.open(file)
    if (!book.sections?.length || book.sections.length > MAX_SECTIONS)
        throw new Error('MOBI 正文目录无效或超过 2000 节')
    const docs = []
    for (const section of book.sections) {
        const text = await (await fetch(await section.load())).text()
        const doc = new DOMParser().parseFromString(text, 'text/html')
        sanitize(doc)
        docs.push(doc)
    }
    const chapter = index => 'chapter-' + index + '.xhtml'
    let anchorNumber = 0
    const resolve = async href => {
        if (!/^(?:filepos:|kindle:pos:)/i.test(href ?? '')) return href
        const location = await book.resolveHref(href)
        if (!location || !docs[location.index]) throw new Error('MOBI 内部链接目标无效')
        const node = location.anchor?.(docs[location.index])
        if (node && !node.id) node.id = 'mobi-anchor-' + anchorNumber++
        return chapter(location.index) + (node?.id ? '#' + encodeURIComponent(node.id) : '')
    }
    for (const doc of docs) {
        for (const link of doc.querySelectorAll('a[href]'))
            link.setAttribute('href', await resolve(link.getAttribute('href')))
    }
    const toc = async (entries, depth = 0) => {
        if (depth > 32) throw new Error('MOBI 目录嵌套过深')
        let result = '<ol>'
        for (const entry of entries) {
            const href = await resolve(entry.href)
            result += '<li><a href="' + escapeXML(href) + '">' + escapeXML(entry.label) + '</a>'
            if (entry.subitems?.length) result += await toc(entry.subitems, depth + 1)
            result += '</li>'
        }
        return result + '</ol>'
    }
    const metadata = book.metadata ?? {}
    const title = metadata.title || 'MOBI 图书'
    const titles = docs.map((doc, i) => doc.querySelector('h1,h2')?.textContent?.trim() || '第 ' + (i + 1) + ' 节')
    const navigation = await toc(book.toc?.length ? book.toc : titles.map((label, i) => ({ label, href: chapter(i) })))
    await writeText('mimetype', 'application/epub+zip')
    await writeText('META-INF/container.xml', '<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>')
    const cover = await book.getCover?.()
    const coverPath = cover ? await exportAsset(URL.createObjectURL(cover)) : null
    for (let index = 0; index < docs.length; index++) {
        const doc = docs[index]
        doc.querySelector('title')?.remove()
        const heading = doc.createElement('title')
        heading.textContent = titles[index]
        doc.head.append(heading)
        const serialized = new XMLSerializer().serializeToString(doc.documentElement)
        await writeText(chapter(index), await rewriteBlobs(serialized), 'application/xhtml+xml')
    }
    await writeText('nav.xhtml', '<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>目录</title></head><body><nav epub:type="toc">' + navigation + '</nav></body></html>', 'application/xhtml+xml')
    const manifest = [...items].map(([path, type], i) => '<item id="i' + i + '" href="' + path + '" media-type="' + escapeXML(type) + '"' + (path === 'nav.xhtml' ? ' properties="nav"' : path === coverPath ? ' properties="cover-image"' : '') + '/>').join('')
    const paths = [...items.keys()]
    const spine = docs.map((_, i) => '<itemref idref="i' + paths.indexOf(chapter(i)) + '"/>').join('')
    await writeText('content.opf', '<?xml version="1.0" encoding="utf-8"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">mobi-' + escapeXML(metadata.identifier || 'local') + '</dc:identifier><dc:title>' + escapeXML(title) + '</dc:title><dc:creator>' + escapeXML((metadata.author ?? []).join('、')) + '</dc:creator><dc:language>' + escapeXML(metadata.language || 'und') + '</dc:language><meta property="dcterms:modified">2000-01-01T00:00:00Z</meta></metadata><manifest>' + manifest + '</manifest><spine>' + spine + '</spine></package>')
    requireOutput(MobiOutput.finish())
    book.destroy?.()
}

// Small Print Replica offset-table reader; MOBI record decompression stays in the MIT engine.
async function printReplica(engine, first) {
    const count = engine.headers.palmdoc.numTextRecords
    if (!count || count > 32768 || first.length < 12) throw new Error('AZW4 记录表无效')
    const view = bytes => new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength)
    if (view(first).getUint32(4) !== 1)
        throw new Error('此 AZW4 包含多个 PDF 文档，当前版本暂不支持，请分别导入 PDF')
    const sections = view(first).getUint32(8)
    if (!sections || sections > 4096) throw new Error('AZW4 分段索引无效或过多')
    const tableEnd = 12 + 8 * sections
    const cached = [first]
    let prefix = first
    while (prefix.length < tableEnd) {
        if (cached.length >= count) throw new Error('AZW4 索引被截断')
        const next = await engine.loadText(cached.length)
        const joined = new Uint8Array(prefix.length + next.length)
        joined.set(prefix); joined.set(next, prefix.length)
        cached.push(next); prefix = joined
    }
    const header = new DataView(await engine.loadRecord(0))
    const declared = header.getUint32(4)
    const index = view(prefix)
    for (let i = 0; i < sections; i++) {
        const offset = index.getUint32(12 + i * 8)
        const length = index.getUint32(16 + i * 8)
        if (offset < tableEnd || offset + length > declared) throw new Error('AZW4 内容索引越界')
    }
    const start = index.getUint32(12)
    const size = index.getUint32(16)
    if (size < 5 || size > 64 * 1024 * 1024) throw new Error('AZW4 内嵌 PDF 无效或超过 64 MiB')
    requireOutput(MobiOutput.begin('document.pdf'))
    let position = 0
    let written = 0
    for (let i = 0; i < count; i++) {
        const bytes = cached[i] ?? await engine.loadText(i)
        const from = Math.max(0, start - position)
        const to = Math.min(bytes.length, start + size - position)
        for (let j = from; j < to; j += CHUNK) {
            const chunk = bytes.subarray(j, Math.min(j + CHUNK, to))
            requireOutput(MobiOutput.append(btoa(String.fromCharCode(...chunk))))
            written += chunk.length
        }
        position += bytes.length
        if (position > 128 * 1024 * 1024) throw new Error('AZW4 展开内容超过 128 MiB')
    }
    if (written !== size) throw new Error('AZW4 内嵌 PDF 被截断')
    requireOutput(MobiOutput.end())
    requireOutput(MobiOutput.finish())
}

try { await convert() } finally {
    for (const url of blobs.keys()) URL.revokeObjectURL(url)
}
