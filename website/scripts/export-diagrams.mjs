#!/usr/bin/env node
// Exports every diagrams/*.drawio to static/img/diagrams/*.svg using the draw.io desktop CLI
// (`brew install --cask drawio`, or set DRAWIO_BIN). Commit both the source and the SVG.
import {execFileSync} from 'node:child_process';
import {existsSync, mkdirSync, readdirSync, readFileSync, writeFileSync} from 'node:fs';
import {join, dirname, basename} from 'node:path';
import {fileURLToPath} from 'node:url';

const websiteDir = join(dirname(fileURLToPath(import.meta.url)), '..');
const srcDir = join(websiteDir, 'diagrams');
const outDir = join(websiteDir, 'static', 'img', 'diagrams');
const bin = process.env.DRAWIO_BIN || (existsSync('/Applications/draw.io.app/Contents/MacOS/draw.io') ? '/Applications/draw.io.app/Contents/MacOS/draw.io' : 'drawio');

mkdirSync(outDir, {recursive: true});
const sources = readdirSync(srcDir).filter((f) => f.endsWith('.drawio'));
if (sources.length === 0) {
  console.log('export-diagrams: no .drawio sources found');
  process.exit(0);
}
for (const file of sources) {
  const out = join(outDir, basename(file, '.drawio') + '.svg');
  execFileSync(bin, ['-x', '-f', 'svg', '-b', '20', '-o', out, join(srcDir, file)], {stdio: 'inherit'});
  // draw.io emits dark-mode adaptive colours (light-dark(...)). The diagrams are designed on a light
  // canvas, so pin the light scheme to keep them identical in both site themes.
  const svg = readFileSync(out, 'utf8')
    .replace(/color-scheme:\s*light dark;?/g, 'color-scheme: light;')
    .replace(/light-dark\(\s*([^,()]+(?:\([^)]*\))?[^,()]*),\s*[^)]*\)/g, '$1');
  writeFileSync(out, svg);
}
console.log(`export-diagrams: ${sources.length} diagram(s) exported to static/img/diagrams`);
