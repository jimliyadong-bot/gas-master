import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readdir, readFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import { join, relative } from 'node:path';
import vm from 'node:vm';

const root = fileURLToPath(new URL('../../main/resources/templates/gas/', import.meta.url));
async function files(dir) {
  const found = [];
  for (const e of await readdir(dir, { withFileTypes: true })) {
    if (e.isDirectory()) found.push(...await files(join(dir, e.name)));
    else if (e.name.endsWith('.html')) found.push(join(dir, e.name));
  }
  return found;
}
// Check JavaScript grammar after replacing server-side expressions, including
// add/edit/detail pages for which an empty local database has no existing row.
for (const file of await files(root)) {
  test(relative(root, file) + ': inline scripts compile', async () => {
    const html = await readFile(file, 'utf8');
    for (const [, attrs, body] of html.matchAll(/<script\b([^>]*)>([\s\S]*?)<\/script>/gi)) {
      if (/\bsrc\s*=/.test(attrs) || !body.trim()) continue;
      const js = body.replace(/\[\[[\s\S]*?\]\]/g, 'null');
      assert.doesNotThrow(() => new vm.Script(js, { filename: file }));
    }
  });
}
