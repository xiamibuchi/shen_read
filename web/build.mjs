import { build } from 'vite';
import { resolve } from 'node:path';

const options = process.argv.slice(2); let outDir;
for (let index = 0; index < options.length; index++) {
  if (options[index] === '--outDir' && options[index + 1]) outDir = resolve(options[++index]);
  else if (options[index].startsWith('--outDir=')) outDir = resolve(options[index].slice('--outDir='.length));
  else throw new Error(`不支持的构建参数：${options[index]}`);
}
const output = outDir ? { outDir } : {};
await build({ configFile: resolve('vite.config.ts'), build: { ...output, emptyOutDir: true } });
await build({ configFile: resolve('vite.frame.config.ts'), build: { ...output, emptyOutDir: false } });
