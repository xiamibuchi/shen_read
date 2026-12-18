import { execFileSync } from 'node:child_process';
import { mkdirSync, readdirSync } from 'node:fs';
import { resolve } from 'node:path';

const source = resolve('../protocol/lan');
const output = resolve('src/generated');
const files = readdirSync(source).filter(name => name.endsWith('.proto')).sort().map(name => resolve(source, name));
if (!files.length) throw new Error('未找到局域网协议定义');
mkdirSync(output, { recursive: true });
const js = resolve(output, 'lan.js');
execFileSync(process.execPath, [resolve('node_modules/protobufjs-cli/bin/pbjs'), '-t', 'static-module', '-w', 'es6', '-o', js, ...files], { stdio: 'inherit' });
execFileSync(process.execPath, [resolve('node_modules/protobufjs-cli/bin/pbts'), '-o', resolve(output, 'lan.d.ts'), js], { stdio: 'inherit' });
