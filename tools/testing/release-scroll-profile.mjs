// External ADB driver for the installed, unmodified Release APK. No app instrumentation.
import { execFileSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import { deflateRawSync } from 'node:zlib';
import { createHash } from 'node:crypto';
import { setTimeout as delay } from 'node:timers/promises';

const sdkRoot = process.env.ANDROID_HOME || process.env.ANDROID_SDK_ROOT;
const sdkAdb = sdkRoot && path.join(sdkRoot, 'platform-tools', process.platform === 'win32' ? 'adb.exe' : 'adb');
const adbPath = process.env.ADB || (sdkAdb && fs.existsSync(sdkAdb) ? sdkAdb : 'adb');
const serial = process.env.ANDROID_SERIAL || 'emulator-5554';
const pkg = 'io.shenread.app';
const out = path.resolve(process.env.PROFILE_DIR || 'tmp/release-scroll-profile');
fs.mkdirSync(out, { recursive: true });
const adb = (...args) => execFileSync(adbPath, ['-s', serial, ...args], { encoding: 'utf8', maxBuffer: 32 * 1024 * 1024 });
const shell = (...args) => adb('shell', ...args);
const json = (name, data) => fs.writeFileSync(path.join(out, name), JSON.stringify(data, null, 2));
const readJson = name => JSON.parse(fs.readFileSync(path.join(out, name), 'utf8'));
const decode = s => s.replace(/&quot;/g, '"').replace(/&apos;/g, "'").replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&amp;/g, '&');
function verifyApk(file = process.env.PROFILE_APK || 'app/build/outputs/apk/release/app-release.apk') {
  const bytes = fs.readFileSync(file), sha256 = createHash('sha256').update(bytes).digest('hex');
  const installedPath = shell('pm', 'path', pkg).trim().replace(/^package:/, '');
  if (!installedPath.startsWith('/data/app/') || installedPath.includes('\n')) throw new Error('安装包路径异常');
  const installedSha256 = shell('sha256sum', installedPath).trim().split(/\s+/)[0];
  if (installedSha256 !== sha256) throw new Error('设备安装包与目标 APK 不一致，禁止开始性能采样');
  const receipt = { package: pkg, serial, file: path.resolve(file), bytes: bytes.length, sha256, installedPath, installedSha256, verifiedAt: new Date().toISOString() };
  json('artifact-verification.json', receipt);
  console.log(JSON.stringify(receipt));
}
function nodes(xml) {
  return [...xml.matchAll(/<node\b[^>]*>/g)].map(m => {
    const n = Object.fromEntries([...m[0].matchAll(/([\w:-]+)="([^"]*)"/g)].map(a => [a[1], decode(a[2])]));
    n.rect = [...(n.bounds || '').matchAll(/\d+/g)].map(x => Number(x[0]));
    return n;
  });
}
function snapshot(name = 'current') {
  shell('uiautomator', 'dump', '/sdcard/reader-scroll-profile-ui.xml');
  const xml = shell('cat', '/sdcard/reader-scroll-profile-ui.xml');
  fs.writeFileSync(path.join(out, name + '.xml'), xml);
  return nodes(xml);
}
function tapNode(n) {
  if (!n || n.rect.length !== 4 || n.rect[2] <= n.rect[0] || n.rect[3] <= n.rect[1]) {
    throw new Error('未找到具有可见范围的可点击节点');
  }
  const [l, t, r, b] = n.rect;
  shell('input', 'tap', String(Math.round((l + r) / 2)), String(Math.round((t + b) / 2)));
}
function tapText(text, at = 0) {
  const list = snapshot().filter(n => n.text === text || n['content-desc'] === text);
  if (!list[at]) throw new Error('未找到入口：' + text);
  tapNode(list[at]);
}
function markers(list) {
  return list.flatMap(n => {
    const text = n.text || n['content-desc'] || '';
    const matches = [...text.matchAll(/C\d{2}P\d{4}/g)].map(m => m[0]);
    const [l, t, r, b] = n.rect;
    return matches.length === 1 && r > l && b > t && b > 300 && t < 2100
      ? [{ marker: matches[0], bounds: n.rect }] : [];
  }).sort((a, b) => a.bounds[1] - b.bounds[1]);
}
function crc32(buffer) {
  let crc = -1;
  for (const byte of buffer) {
    crc ^= byte;
    for (let i = 0; i < 8; i++) crc = (crc >>> 1) ^ (crc & 1 ? 0xedb88320 : 0);
  }
  return (crc ^ -1) >>> 0;
}
function zip(entries, file) {
  const locals = [], central = [];
  let offset = 0;
  for (const [name, value] of entries) {
    const nameBytes = Buffer.from(name), bytes = Buffer.from(value);
    const method = name === 'mimetype' ? 0 : 8;
    const compressed = method ? deflateRawSync(bytes) : bytes;
    const header = Buffer.alloc(30);
    header.writeUInt32LE(0x04034b50); header.writeUInt16LE(20, 4);
    header.writeUInt16LE(method, 8); header.writeUInt32LE(crc32(bytes), 14);
    header.writeUInt32LE(compressed.length, 18); header.writeUInt32LE(bytes.length, 22); header.writeUInt16LE(nameBytes.length, 26);
    const directory = Buffer.alloc(46);
    directory.writeUInt32LE(0x02014b50); directory.writeUInt16LE(20, 4); directory.writeUInt16LE(20, 6);
    header.copy(directory, 8, 6, 28); directory.writeUInt32LE(offset, 42);
    locals.push(header, nameBytes, compressed); central.push(directory, nameBytes);
    offset += header.length + nameBytes.length + compressed.length;
  }
  const end = Buffer.alloc(22), centralBytes = Buffer.concat(central);
  end.writeUInt32LE(0x06054b50); end.writeUInt16LE(entries.length, 8); end.writeUInt16LE(entries.length, 10);
  end.writeUInt32LE(centralBytes.length, 12); end.writeUInt32LE(offset, 16);
  fs.writeFileSync(file, Buffer.concat([...locals, centralBytes, end]));
}
function generate() {
  const paragraph = (c, p) => 'C' + String(c).padStart(2, '0') + 'P' + String(p).padStart(4, '0') + ' ' +
    '这是用于实测上下连续滚动的正文，观察跨分块与跨章节时内容是否及时显示，保留正常的阅读排版。'.repeat(3);
  const chapters = [1400, 1400, 24, 24], title = 'ReleaseScrollEPUB20261110';
  const item = (i) => '<item id="c' + i + '" href="c' + i + '.xhtml" media-type="application/xhtml+xml"/>';
  const entries = [
    ['mimetype', 'application/epub+zip'],
    ['META-INF/container.xml', '<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>'],
    ['OPS/content.opf', '<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">' + title + '</dc:identifier><dc:title>' + title + '</dc:title><dc:language>zh</dc:language><meta property="dcterms:modified">2026-11-10T00:00:00Z</meta></metadata><manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>' + chapters.map((_, i) => item(i + 1)).join('') + '</manifest><spine>' + chapters.map((_, i) => '<itemref idref="c' + (i + 1) + '"/>').join('') + '</spine></package>'],
    ['OPS/nav.xhtml', '<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>目录</title></head><body><nav epub:type="toc"><ol>' + chapters.map((_, i) => '<li><a href="c' + (i + 1) + '.xhtml">第' + (i + 1) + '章</a></li>').join('') + '</ol></nav></body></html>'],
  ];
  const sourceSizes = [];
  chapters.forEach((count, i) => {
    const html = '<html xmlns="http://www.w3.org/1999/xhtml"><head><title>第' + (i + 1) + '章</title></head><body><h1>第' + (i + 1) + '章</h1>' +
      Array.from({ length: count }, (_, p) => '<p id="p' + (p + 1) + '">' + paragraph(i + 1, p + 1) + '</p>').join('') + '</body></html>';
    entries.push(['OPS/c' + (i + 1) + '.xhtml', html]); sourceSizes.push(Buffer.byteLength(html));
  });
  zip(entries, path.join(out, title + '.epub'));
  const txtTitle = 'ReleaseScrollTXT20261110';
  fs.writeFileSync(path.join(out, txtTitle + '.txt'), Array.from({ length: 4 }, (_, c) =>
    '第' + (c + 1) + '章 测量章节\n' + Array.from({ length: 80 }, (_, p) => paragraph(c + 1, p + 1)).join('\n')).join('\n'));
  json('fixtures.json', { title, chapters, sourceSizes, paragraphCharacters: paragraph(1, 1).length, txtTitle });
  for (const file of [title + '.epub', txtTitle + '.txt']) adb('push', path.join(out, file), '/sdcard/Download/' + file);
  console.log(JSON.stringify(readJson('fixtures.json')));
}
function frameRows(text) {
  const sections = text.split('---PROFILEDATA---'), result = [];
  for (let i = 1; i < sections.length; i += 2) {
    const lines = sections[i].trim().split(/\r?\n/), headers = lines.shift().split(',');
    for (const line of lines) {
      if (!/^\d+,/.test(line)) continue;
      const values = line.split(',').map(Number), row = Object.fromEntries(headers.map((h, j) => [h, values[j]]));
      if (row.IntendedVsync > 0 && row.FrameCompleted > row.IntendedVsync) result.push(row);
    }
  }
  return result;
}
const percentile = (a, q) => a.length ? [...a].sort((x, y) => x - y)[Math.max(0, Math.ceil(a.length * q) - 1)] : 0;
function stats(rows) {
  const valid = rows.filter(r => r.Flags === 0), times = valid.map(r => (r.FrameCompleted - r.IntendedVsync) / 1e6);
  return { frames: valid.length, nonzeroFlagFrames: rows.length - valid.length, p50Ms: percentile(times, .5),
    p95Ms: percentile(times, .95), p99Ms: percentile(times, .99), maxMs: Math.max(0, ...times),
    over16_67: times.filter(t => t > 1000 / 60).length, over33_33: times.filter(t => t > 1000 / 30).length,
    over50: times.filter(t => t > 50).length, over100: times.filter(t => t > 100).length,
    missedDeadline: valid.filter(r => r.FrameDeadline > 0 && r.FrameCompleted > r.FrameDeadline).length };
}
function chunkMap() {
  const root = '/data/user/0/' + pkg + '/cache/epub-chunks-v2';
  const folders = shell('su', '0', 'ls', root).trim().split(/\s+/), blocks = [];
  for (const folder of folders) {
    const archive = execFileSync(adbPath, ['-s', serial, 'exec-out', 'su', '0', 'tar', '-cf', '-', '-C', root, folder], { maxBuffer: 32 * 1024 * 1024 });
    for (let at = 0; at + 512 <= archive.length;) {
      const header = archive.subarray(at, at + 512), name = header.subarray(0, 100).toString().replace(/\0.*$/s, '');
      if (!name) break;
      const size = parseInt(header.subarray(124, 136).toString().replace(/\0.*$/s, '').trim(), 8) || 0;
      if (name.endsWith('.xhtml')) {
        const text = archive.subarray(at + 512, at + 512 + size).toString('utf8');
        const ids = [...text.matchAll(/C\d{2}P\d{4}/g)].map(m => m[0]);
        if (ids.length) blocks.push({ folder, file: name, chapter: ids[0].slice(0, 3), first: ids[0], last: ids.at(-1), paragraphs: ids.length });
      }
      at += 512 + Math.ceil(size / 512) * 512;
    }
  }
  json('chunk-map.json', blocks); console.log(JSON.stringify(blocks));
}
async function sample(label, direction = 'forward') {
  const beforeNodes = snapshot(), before = markers(beforeNodes);
  if (!beforeNodes.some(n => n.package === pkg)) throw new Error('前台不是目标 Release 应用，取消本次采样');
  const beforeImage = execFileSync(adbPath, ['-s', serial, 'exec-out', 'screencap', '-p']);
  await delay(900);
  const baseline = frameRows(shell('dumpsys', 'gfxinfo', pkg, 'framestats'));
  const cutoff = Math.max(0, ...baseline.map(r => r.IntendedVsync));
  const from = Number(process.env.SWIPE_START_Y || 1900), to = Number(process.env.SWIPE_END_Y || 650);
  const duration = Number(process.env.SWIPE_DURATION_MS || 550);
  const start = direction === 'backward' ? to : from, end = direction === 'backward' ? from : to;
  shell('dumpsys', 'gfxinfo', pkg, 'reset');
  shell('input swipe 540 ' + start + ' 540 ' + end + ' ' + duration);
  const dumps = [];
  for (let at = 0; at < 3; at++) {
    if (at) await delay(800);
    dumps.push(shell('dumpsys', 'gfxinfo', pkg, 'framestats'));
  }
  const unique = new Map(dumps.flatMap(frameRows).filter(r => r.IntendedVsync > cutoff)
    .map(r => [r.IntendedVsync + ':' + r.FrameTimelineVsyncId, r]));
  const frames = [...unique.values()].sort((a, b) => a.IntendedVsync - b.IntendedVsync);
  const afterNodes = snapshot(), after = markers(afterNodes), stamp = Date.now();
  if (!afterNodes.some(n => n.package === pkg)) throw new Error('采样期间前台应用已切换，本次数据不入库');
  fs.writeFileSync(path.join(out, label + '-' + stamp + '-before.png'), beforeImage);
  fs.writeFileSync(path.join(out, label + '-' + stamp + '-after.png'), execFileSync(adbPath, ['-s', serial, 'exec-out', 'screencap', '-p']));
  dumps.forEach((raw, at) => fs.writeFileSync(path.join(out, label + '-' + stamp + '-gfx-' + at + '.txt'), raw));
  const webTitles = ns => ns.filter(n => n.class === 'android.webkit.WebView').map(n => ({ title: n.text, bounds: n.rect }));
  const result = { label, stamp, serial, direction, gesture: { x: 540, startY: start, endY: end, durationMs: duration }, before, after, webBefore: webTitles(beforeNodes), webAfter: webTitles(afterNodes), summary: stats(frames), frames };
  json(label + '-' + stamp + '.json', result); console.log(JSON.stringify({ label, before, after, ...result.summary }));
}

async function position(marker) {
  let current = snapshot();
  if (!current.some(n => n.text === '书内搜索')) {
    tapNode(current.find(n => n.text === '搜索'));
    current = snapshot();
  }
  tapNode(current.find(n => n.class === 'android.widget.EditText'));
  shell('input keyevent 123; input keyevent ' + Array(16).fill('67').join(' '));
  shell('input', 'text', marker);
  shell('input', 'keyevent', '66');
  await delay(700);
  current = snapshot();
  const hit = current.find(n => n.class === 'android.widget.TextView' && n.text.includes(marker) && n.rect[1] > 900);
  if (!hit) throw new Error('搜索定位未命中：' + marker);
  tapNode(hit);
  await delay(1400);
  const visible = markers(snapshot());
  const accessibleTarget = visible.some(n => n.marker === marker);
  fs.writeFileSync(path.join(out, 'position-' + marker + '.png'), execFileSync(adbPath, ['-s', serial, 'exec-out', 'screencap', '-p']));
  json('last-position.json', { marker, accessibleTarget, visible });
  console.log(JSON.stringify({ positioned: marker, accessibleTarget, visible }));
}

const [command, ...args] = process.argv.slice(2);
if (command === 'generate') generate();
else if (command === 'verify') verifyApk(args[0]);
else if (command === 'ui') console.log(JSON.stringify(snapshot().filter(n => n.text || n['content-desc']).map(n => ({ text: n.text, desc: n['content-desc'], rect: n.rect, cls: n.class })), null, 2));
else if (command === 'tap') tapText(args[0], Number(args[1] || 0));
else if (command === 'tap-class') tapNode(snapshot().filter(n => n.class === args[0])[Number(args[1] || 0)]);
else if (command === 'result') tapNode(snapshot().find(n => n.class === 'android.widget.TextView' && n.text.includes(args[0]) && n.rect[1] > 900));
else if (command === 'position') await position(args[0]);
else if (command === 'sample') {
  verifyApk();
  await sample(args[0], args[1]);
}
else if (command === 'series') {
  verifyApk();
  for (let at = 1; at <= Number(args[1] || 3); at++) await sample(args[0] + '-' + at, args[2]);
}
else if (command === 'map') chunkMap();
else if (command === 'shell') console.log(shell(...args));
else if (command) throw new Error('命令：verify [apk] | generate | ui | tap <text> [index] | position <marker> | sample <label> [backward] | series <label> <count> [backward] | map | shell <args>');

export { stats, frameRows };
