// Run from any directory with node scripts/test_wiki.cjs.
const assert = require("node:assert/strict");
global.window = {};
require("../docs/wiki/wiki-data.js");
const { zh, en } = window.WIKI_DATA;
assert.deepEqual(zh.map(p => p.id), en.map(p => p.id));
const sections = new Map();
for (const lang of ["zh", "en"]) {
  for (const page of window.WIKI_DATA[lang]) {
    const headings = [...page.html.matchAll(/<h([23])([^>]*)>([\s\S]*?)<\/h\1>/g)];
    const ids = headings.map(([, level, attrs, title]) => {
      assert.ok(title.trim(), page.id);
      const id = /id="([a-z0-9-]+)"/.exec(attrs)?.[1];
      assert.ok(id?.startsWith(page.id + "-"), title);
      return id;
    });
    assert.equal(ids.length, new Set(ids).size);
    if (lang === "en") assert.deepEqual(ids, sections.get(page.id));
    sections.set(page.id, ids);
  }
}
for (const page of [...zh, ...en]) {
  for (const [, path] of page.html.matchAll(/href="#(?:zh|en)\/([^"]+)"/g)) {
    const [id, section] = path.split("/");
    assert.ok(sections.has(id), path);
    if (section) assert.ok(sections.get(id).includes(section), path);
  }
}
console.log("Bilingual wiki links verified across", sections.size, "pages and",
  [...sections.values()].flat().length, "sections per language.");
