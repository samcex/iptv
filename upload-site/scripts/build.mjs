import { readFile, writeFile } from 'node:fs/promises';
const page = await readFile('worker/index.html', 'utf8');
const server = await readFile('worker/index.js', 'utf8');
await writeFile('dist/server/index.js', 'const PAGE = ' + JSON.stringify(page) + ';\n' + server);
