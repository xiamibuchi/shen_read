const fs = require('node:fs');
const path = require('node:path');
const output = path.resolve(process.argv[2], 'web-console');
fs.mkdirSync(output, {recursive: true});
fs.copyFileSync(path.join('node_modules', 'eruda', 'eruda.js'), path.join(output, 'eruda.js'));
fs.copyFileSync('ERUDA_LICENSE.txt', path.join(output, 'LICENSE.txt'));
fs.copyFileSync('bootstrap.js', path.join(output, 'bootstrap.js'));
