import {build} from 'esbuild';
import {mkdir, copyFile, writeFile, readFile} from 'node:fs/promises';
import {resolve} from 'node:path';

const destination = resolve(process.argv[2] || 'dist', 'code-editor');
await mkdir(destination, {recursive: true});
const result = await build({entryPoints: ['src/editor.js'], bundle: true, minify: true,
  target: ['chrome91'], outfile: resolve(destination, 'editor.js'), metafile: true, legalComments: 'eof'});
await copyFile('src/index.html', resolve(destination, 'index.html'));
const validator = await build({entryPoints: ['src/validator.js'], bundle: true, minify: true,
  target: ['chrome91'], outfile: resolve(destination, 'validator.js'), metafile: true});
const packages = new Set([...Object.keys(result.metafile.inputs), ...Object.keys(validator.metafile.inputs)].flatMap(path => {
  const match = path.match(/node_modules\/((?:@[^/]+\/)?[^/]+)/);
  return match ? [match[1]] : [];
}));
const notices = [];
for (const name of [...packages].sort()) {
  for (const filename of ['LICENSE', 'LICENSE.txt', 'LICENSE.md']) {
    try { notices.push(`${name}\n${await readFile(`node_modules/${name}/${filename}`, 'utf8')}`); break; }
    catch (error) { if (error.code !== 'ENOENT') throw error; }
  }
}
await writeFile(resolve(destination, 'LICENSES.txt'), notices.join('\n\n'));
