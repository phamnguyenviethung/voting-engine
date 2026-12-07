#!/usr/bin/env node
// Keeps the Vietnamese documentation and blog free of conversational wording. Fails when a page, a
// blog post, the landing page or the site configuration contains wording that addresses the reader
// directly, refers to the project brief or to a learning exercise, or records decisions in
// conversational form. Docs pages are a technical reference, so they are also checked for the
// narrative devices that belong to the blog: concept boxes, the first-person plural, naive-approach
// walkthroughs and design-rationale sections.
import {readFileSync, readdirSync, statSync} from 'node:fs';
import {join, dirname, relative} from 'node:path';
import {fileURLToPath} from 'node:url';

const websiteDir = join(dirname(fileURLToPath(import.meta.url)), '..');

const banned = [
  {re: /\bbạn\b/i, why: 'addresses the reader directly; use a neutral subject'},
  {re: /study guide|study docs/i, why: 'the site is technical documentation, not a study guide'},
  {re: /mục tiêu học|dự án học|luyện|bài học từ|tự học|học tập|lộ trình học|cách học/i, why: 'learning-oriented wording'},
  {re: /ôn tập/i, why: 'use "câu hỏi thường gặp" / "tham chiếu"'},
  {re: /đã chốt|đã quyết|quyết định của dự án/i, why: 'conversational record of a decision; use "chính sách thiết kế"'},
  {re: /\bbrief\b/i, why: 'documentation must not refer to the original project brief'},
  {re: /\b(nhé|nha|hãy)\b/i, why: 'conversational tone'},
];

const docsOnly = [
  {re: /:::info\[Khái niệm/, why: 'concept boxes belong to the blog; link the glossary instead'},
  {re: /\bchúng ta\b/i, why: 'narrative voice belongs to the blog'},
  {re: /ngây thơ/i, why: 'naive-approach walkthroughs belong to the blog'},
  {re: /Suy luận từ code/, why: 'design rationale belongs to the blog'},
  {re: /^#{2,4} .*(Quyết định:|Đánh đổi|Rút ra|Câu hỏi thường gặp|Phương án)/, why: 'design-rationale section; docs describe the system only'},
  {re: /\*\*(Đánh đổi|Phương án khác|Phương án đã xét|Vì sao)[.:]?\*\*/, why: 'design-rationale paragraph; docs describe the system only'},
];

function walk(dir) {
  return readdirSync(dir).flatMap((name) => {
    const p = join(dir, name);
    if (statSync(p).isDirectory()) return name === 'node_modules' || name === 'build' ? [] : walk(p);
    return /\.(mdx?|tsx?)$/.test(p) ? [p] : [];
  });
}

const docsDir = join(websiteDir, 'docs');
const files = [
  ...walk(docsDir),
  ...walk(join(websiteDir, 'blog')),
  ...walk(join(websiteDir, 'src')),
  join(websiteDir, 'docusaurus.config.ts'),
  join(websiteDir, 'sidebars.ts'),
];

const problems = [];
for (const file of files) {
  readFileSync(file, 'utf8')
    .split('\n')
    .forEach((line, i) => {
      const rules = file.startsWith(docsDir) && !relative(docsDir, file).startsWith('_') ? [...banned, ...docsOnly] : banned;
      for (const {re, why} of rules) {
        const m = line.match(re);
        if (m) problems.push(`${relative(websiteDir, file)}:${i + 1}: "${m[0]}" (${why})`);
      }
    });
}

if (problems.length) {
  console.error(problems.join('\n'));
  console.error(`\ncheck-tone: ${problems.length} problem(s)`);
  process.exit(1);
}
console.log(`check-tone: ${files.length} files OK`);
