import test from 'node:test';
import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import {
  addFrame,
  empty,
  view,
  saveBook,
  setBookTrash,
  project,
  moveSheets,
  patch,
  numberOf,
  merge,
  retention,
  rotateScan,
  media,
  applyAnswer,
  Archive,
} from '../src/archive';
import { idle, requests, statusFor, type Job } from '../src/session';

const file = () => randomUUID() + '.jpg';
const id = 'b-journal';
const meta = { name: 'Test', color: '#345c53', prompt: 'Example', cover: '' };
const answer = { model: 'test', text: '## Field notes', partial: false, number: '47', cover: false };
function example() {
  const first = addFrame(saveBook(empty(), id, meta), file(), [file(), file()], false);
  const second = addFrame(first, file(), [file()], false);
  const [cover, page, other] = view(second).ids;
  const doc = saveBook(moveSheets(second, [cover, page], { book: id }), id, { ...meta, cover });
  return { doc, cover, page, other };
}
test('turns keep the scan, shared original, number and reply through v3 backups', () => {
  for (const partial of [false, true]) {
    const { doc, page, cover } = example();
    const initial = view(doc).page(page);
    let d = applyAnswer(doc, page, initial.version, initial.image, { ...answer, partial });
    if (partial) d = patch(d, { [page]: { manual: '87' } });
    const original = view(d).page(page);
    const files = media(d);
    for (let i = 1; i <= 4; i++) {
      d = rotateScan(d, page, initial.version);
      const restored = merge(empty(), JSON.parse(JSON.stringify(d)));
      const p = view(restored).page(page);
      assert.deepEqual(p, { ...original, turns: i % 4 });
      assert.equal(numberOf(p), partial ? '87' : '47');
      assert.equal(statusFor(p), partial ? 'partial' : 'done');
      assert.deepEqual(view(restored).page(cover), view(doc).page(cover));
      assert.deepEqual(media(restored), files);
      assert.deepEqual(project(restored), project(d));
      assert.deepEqual(requests(d, idle, [page]), []);
      assert.equal(requests(d, idle, [page], true)[0]?.turns, partial ? i % 4 : undefined);
    }
    assert.throws(() => rotateScan(d, page, 'obsolete'));
    assert.throws(() => rotateScan(setBookTrash(d, id, true), page, initial.version));
  }
});
test('rotate preserves errors and active jobs and only affects future explicit requests', () => {
  const { doc, page } = example(),
    p = view(doc).page(page);
  const first = requests(doc, idle, [page])[0];
  const d = rotateScan(doc, page, p.version);
  for (const state of ['sending', 'waiting', 'error'] as const) {
    const j: Job = {
      page,
      version: p.version,
      attempt: 'old',
      state,
      model: 'test',
      message: 'test',
      image: p.image,
    };
    const q = { ...idle, jobs: [j] };
    assert.equal(statusFor(view(d).page(page), j), state);
    assert.deepEqual(requests(d, q, [page], false), []);
    const retry = requests(d, q, [page], true);
    assert.equal(retry.length, state === 'error' ? 1 : 0);
    if (state === 'error') assert.deepEqual(retry[0], { ...first, turns: 1, expectedAttempt: 'old' });
  }
  assert.equal(first.turns, 0);
  assert.deepEqual(requests(d, idle, [page])[0], { ...first, turns: 1 });
});
test('book in bin keeps cover, suppresses requests and preserves late replies and numbers', () => {
  const { doc, cover, page, other } = example();
  const old = view(doc).page(page);
  const trashed = setBookTrash(doc, id, true, 500);
  const a = view(trashed);
  assert.deepEqual(a.books, []);
  assert.deepEqual(a.trashedBooks, [id]);
  assert.deepEqual(a.group(''), [other]);
  assert.deepEqual(a.bundled, new Set([cover, page]));
  assert.deepEqual(
    project(trashed).find((row) => row[0] === id),
    [id, 500],
  );
  assert.deepEqual(
    project(trashed)
      .find((row) => row[0] === page)
      ?.slice(3),
    [0, 0, 500],
  );
  assert.deepEqual(requests(trashed, idle, [page, cover]), []);
  assert.equal(moveSheets(trashed, [other], { book: id }).edits.length, trashed.edits.length);
  assert.deepEqual(merge(trashed, doc), trashed);
  const late = applyAnswer(trashed, page, old.version, old.image, answer);
  const restored = setBookTrash(merge(empty(), late), id, false, 600);
  const b = view(merge(restored, trashed));
  assert.deepEqual(b.books, [id]);
  assert.deepEqual(b.group(id), [page]);
  assert.equal(b.cover(cover), true);
  assert.equal(numberOf(b.page(page)), '47');
  assert.equal(b.page(page).answer?.text, answer.text);
  assert.equal(b.page(page).trashedAt, 0);
  assert.equal(b.bundled.size, 0);
  assert.throws(() => setBookTrash(trashed, id, false, 500 + retention));
});
test('independent sheet retains its own clock in either recovery order', () => {
  const { doc, cover, page } = example();
  const trash = setBookTrash(moveSheets(doc, [page], { trash: true }, 100), id, true, 300);
  assert.deepEqual([...view(trash).bundled], [cover]);
  assert.equal(view(trash).page(page).trashedAt, 100);
  assert.throws(() => moveSheets(trash, [page], { trash: false }, 100 + retention));
  const whenBookFirst = moveSheets(setBookTrash(trash, id, false, 400), [page], { trash: false }, 550);
  assert.deepEqual(view(whenBookFirst).group(id), [page]);
  const whenPageFirst = setBookTrash(moveSheets(trash, [page], { trash: false }, 400), id, false, 550);
  assert.deepEqual(view(whenPageFirst).group(''), [page, view(doc).group('')[0]]);
  assert.deepEqual(view(merge(whenPageFirst, trash)).group(id), []);
});
test('empty books expire and unrelated new scans survive stale imports', () => {
  const { doc, cover, page, other } = example();
  const emptyBin = setBookTrash(saveBook(empty(), id, meta), id, true, 100);
  assert.deepEqual(project(emptyBin), [[id, 100]]);
  assert.deepEqual(view(setBookTrash(emptyBin, id, false, 150)).books, [id]);
  const old = moveSheets(doc, [other], { book: id });
  assert.deepEqual(view(merge(setBookTrash(doc, id, true, 300), old)).group(''), [other]);
  const gone: Archive = { ...empty(), removed: [id, cover, page, view(doc).page(cover).frame] };
  const imported = merge(gone, { ...old, version: 2 });
  assert.deepEqual(view(imported).books, []);
  assert.deepEqual(view(imported).ids, [other]);
  assert.deepEqual(view(imported).group(''), [other]);
  assert.deepEqual(merge(imported, old), imported);
  assert.deepEqual(merge(empty(), imported), imported);
});
test('v2 upgrades and validates cover membership, removal metadata and orientation', () => {
  const { doc, page, cover, other } = example();
  assert.deepEqual(merge(empty(), { ...doc, version: 2 }), doc);
  assert.throws(() => saveBook(doc, id, { ...meta, cover: other }));
  const swap = saveBook(doc, id, { ...meta, cover: page });
  assert.deepEqual(view(swap).group(id), [cover]);
  assert.deepEqual(view(saveBook(swap, id, meta)).group(id), [cover, page]);
  const bad = patch(doc, { [id]: { bin: ['p-nonexistent'] } }, 300);
  assert.throws(() => merge(empty(), bad));
  assert.throws(() => merge(empty(), { ...setBookTrash(doc, id, true), version: 2 }));
  assert.throws(() => merge(empty(), patch(doc, { [page]: { turns: -1 } })));
});
