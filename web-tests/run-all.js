/**
 * 独立运行 tests/ 目录下全部 Web 回归测试（Node 原生零依赖）。
 * 任一测试脚本失败时立即以非零退出码终止。
 */
const { execFileSync } = require('node:child_process');
const fs = require('node:fs');
const path = require('node:path');

const testsDir = __dirname;
const files = fs
  .readdirSync(testsDir)
  .filter((name) => name.endsWith('.test.js'))
  .sort();

if (files.length === 0) {
  console.error('未找到任何 *.test.js 测试文件');
  process.exit(1);
}

for (const file of files) {
  const fullPath = path.join(testsDir, file);
  execFileSync(process.execPath, [fullPath], { stdio: 'inherit' });
}

console.log(`ALL WEB TESTS PASSED (${files.length} files)`);
