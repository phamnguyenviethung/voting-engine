#!/usr/bin/env node
// Verifies that the documentation pages and blog posts only reference things that exist in the repository:
//   - repo paths in inline code or code-block titles (voting-service/…, campaign-service/…,
//     credit-service/…, platform-common/…, contracts/…, deploy/…, docs/…)
//   - Go test names (`TestXxx`) → a `func TestXxx(` in voting-service
//   - Java test methods written as `SomethingTest.methodName` or bare camelCase names listed in
//     test tables → a `void methodName(` in campaign-service, credit-service, platform-common
// Exits 1 and lists every dangling reference.
import {readFileSync, readdirSync, statSync, existsSync} from 'node:fs';
import {join, dirname, relative} from 'node:path';
import {fileURLToPath} from 'node:url';

const websiteDir = join(dirname(fileURLToPath(import.meta.url)), '..');
const repoRoot = join(websiteDir, '..');
const contentDirs = [join(websiteDir, 'docs'), join(websiteDir, 'blog')];
const javaModules = ['campaign-service', 'credit-service', 'identity-service', 'payment-service', 'platform-common'];

function walk(dir, filter) {
  return readdirSync(dir).flatMap((name) => {
    const p = join(dir, name);
    if (statSync(p).isDirectory()) {
      return name === 'node_modules' || name === 'target' || name === '.git' ? [] : walk(p, filter);
    }
    return filter(p) ? [p] : [];
  });
}

const docs = contentDirs.flatMap((dir) => walk(dir, (p) => /\.mdx?$/.test(p) && !/\/_[^/]+$/.test(p)));
const goSources = walk(join(repoRoot, 'voting-service'), (p) => p.endsWith('_test.go'))
  .map((p) => readFileSync(p, 'utf8'))
  .join('\n');
const javaSources = javaModules
  .flatMap((dir) => walk(join(repoRoot, dir), (p) => p.endsWith('.java')))
  .map((p) => readFileSync(p, 'utf8'))
  .join('\n');

const pathRe = /(?:voting-service|campaign-service|credit-service|identity-service|payment-service|platform-common|contracts|deploy|docs|\.github)\/[A-Za-z0-9_.\-/]+/g;
const codeSpanRe = /`([^`\n]+)`/g;
const titleRe = /```\w+\s+title="([^"]+)"/g;
const goTestRe = /^Test[A-Z][A-Za-z0-9_]*$/;
const javaMethodRe = /^(?:[A-Z][A-Za-z]+(?:Test|IntegrationTest)\.)?([a-z][A-Za-z0-9]+)$/;

const problems = [];
let checked = 0;

for (const file of docs) {
  const text = readFileSync(file, 'utf8');
  const rel = relative(websiteDir, file);
  const candidates = [];
  for (const m of text.matchAll(codeSpanRe)) candidates.push(m[1]);
  for (const m of text.matchAll(titleRe)) candidates.push(m[1]);

  for (const raw of candidates) {
    for (const m of raw.matchAll(pathRe)) {
      const p = m[0].replace(/[.,:;)]+$/, '').replace(/\/\*+$/, '');
      checked++;
      if (!existsSync(join(repoRoot, p))) problems.push(`${rel}: missing path ${p}`);
    }
    const token = raw.trim();
    // Go test names; wildcard names such as TestCastVote* are prefixes.
    const goName = token.replace(/\*$/, '');
    if (goTestRe.test(goName)) {
      checked++;
      const found = token.endsWith('*')
        ? new RegExp(`func ${goName}[A-Za-z0-9_]*\\(`).test(goSources)
        : goSources.includes(`func ${goName}(`);
      if (!found) problems.push(`${rel}: unknown Go test ${token}`);
    }
    // Java test methods: only names in "Class.method" form or camelCase names that look like tests.
    const jm = token.match(javaMethodRe);
    if (jm && (token.includes('Test.') || /^[a-z]+[A-Z].*(?:Are|Is|Never|Use|Wait|Change|Go|Settle|Keep|Cut|End|Publish|Run)/.test(token))) {
      if (/\(/.test(token)) continue;
      checked++;
      if (!javaSources.includes(`void ${jm[1]}(`)) problems.push(`${rel}: unknown Java test ${token}`);
    }
  }
}

if (problems.length > 0) {
  console.error(problems.join('\n'));
  console.error(`\n${problems.length} dangling reference(s) out of ${checked} checked.`);
  process.exit(1);
}
console.log(`check-paths: ${checked} references OK across ${docs.length} pages.`);
