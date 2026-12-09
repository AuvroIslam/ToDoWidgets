import { test } from "node:test";
import assert from "node:assert/strict";
import { decodeList, dayOf, newPairCode, CODE_ALPHABET, orderOf, splitLink, sortLists, toView } from "./model.ts";

test("a cloud list is cleaned like on the phone", () => {
  const list = decodeList("L", {
    name: "  Shop\nping ",
    accent: 9,
    tasks: {
      a: { title: "Milk", done: false, createdAt: 1, updatedAt: 2 },
      b: { title: "  ", done: true, createdAt: 2 },
      c: { done: true, updatedAt: 9 }, // a fragment: no title
      "bad/id": { title: "x", createdAt: 1 },
      d: { title: "Link", createdAt: 3, url: "javascript:alert(1)" },
    },
    order: ["a", 5],
  });
  assert.ok(list);
  assert.equal(list.name, "Shop ping");
  assert.equal(list.accent, 3);
  assert.deepEqual(Object.keys(list.tasks).sort(), ["a", "d"]);
  assert.equal(list.tasks.d.url, null);
  assert.deepEqual(list.order, ["a"]);
});

test("a deleted list is not shown", () => {
  assert.equal(decodeList("L", { deletedAt: 5, updatedAt: 5 }), null);
});

test("tasks the order does not know yet go on top, newest first", () => {
  const t = (id: string, createdAt: number) => ({ id, title: id, done: false, createdAt, updatedAt: createdAt });
  const tasks = { a: t("a", 1), b: t("b", 2), c: t("c", 5), d: t("d", 4) };
  assert.deepEqual(orderOf(["b", "gone", "a", "b"], tasks), ["c", "d", "b", "a"]);
});

test("view keeps the display order", () => {
  const list = decodeList("L", {
    name: "N",
    order: ["b", "a"],
    tasks: { a: { title: "A", createdAt: 1 }, b: { title: "B", createdAt: 2 } },
  })!;
  assert.deepEqual(toView(list).tasks.map((x) => x.id), ["b", "a"]);
});

test("lists follow the account order, unknown ones last by age", () => {
  const mk = (id: string, createdAt: number) => decodeList(id, { name: id, createdAt })!;
  const sorted = sortLists([mk("a", 1), mk("b", 2), mk("c", 3), mk("d", 0)], ["c", "a"]);
  assert.deepEqual(sorted.map((l) => l.id), ["c", "a", "d", "b"]);
});

test("a day runs from 4 am to 4 am", () => {
  const at = (h: number, m = 0) => new Date(2026, 11, 7, h, m).getTime();
  assert.equal(dayOf(at(3, 59)), dayOf(at(0, 1)));
  assert.equal(dayOf(at(4, 0)), dayOf(at(3, 59)) + 1);
  assert.equal(dayOf(at(23, 0)), dayOf(at(4, 0)));
});

test("links are lifted out of typed text", () => {
  assert.deepEqual(splitLink("Watch https://youtu.be/abc"), { title: "Watch", url: "https://youtu.be/abc" });
  // Sentence punctuation after a link is not part of it (same as TaskLinks on the phone).
  assert.equal(splitLink("See https://example.com/x).").url, "https://example.com/x");
  assert.deepEqual(splitLink("https://www.example.com/a/"), { title: "example.com/a", url: "https://www.example.com/a/" });
  assert.deepEqual(splitLink("just words"), { title: "just words", url: null });
});

test("pair codes use the unambiguous alphabet", () => {
  const code = newPairCode((n) => Uint8Array.from({ length: n }, (_, i) => i * 37));
  assert.equal(code.length, 8);
  for (const ch of code) assert.ok(CODE_ALPHABET.includes(ch));
});
