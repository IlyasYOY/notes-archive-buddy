import test from 'node:test';
import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import {
  cards,
  collections,
  collectionView,
  layers,
  STACK,
  FIRST,
  LAST,
  RECENT,
  recentSheets,
  reconcile,
  reorder,
  resolveCard,
  step,
  toggle,
} from '../src/shelf';
import { addFrame, empty, view, moveSheets, saveBook, setBookTrash, merge } from '../src/archive';

const noSheets = { stack: [], recent: [] };
const assigned = { stack: [], recent: ['one'] };
const loose = { stack: ['one'], recent: ['one'] };
const none = { favorites: [], others: [] };
const books = ['a', 'b', 'c', 'd'];
const order = { favorites: ['b', 'a'], others: ['d', 'c'] };

test('empty library, loose scans and the two creation cards', () => {
  assert.deepEqual(cards(none, [], noSheets), [LAST]);
  assert.deepEqual(cards(none, [], loose), [FIRST, STACK, RECENT, LAST]);
  assert.deepEqual(cards(order, books, noSheets), [FIRST, 'b', 'a', 'd', 'c', LAST]);
  assert.deepEqual(cards(order, books, assigned), [FIRST, 'b', 'a', 'd', 'c', RECENT, LAST]);
});
test('relaunch starts at first cover; removed page falls back to adjacent cover', () => {
  const before = cards(order, books, assigned);
  assert.equal(resolveCard(before, [], ''), 'b');
  assert.equal(resolveCard(before, [LAST], LAST), 'b');
  assert.equal(resolveCard(before, before, FIRST), FIRST);
  assert.equal(resolveCard(cards(order, books, noSheets), before, RECENT), 'c');
  assert.equal(resolveCard(cards(order, ['a', 'd'], assigned), before, 'b'), 'a');
  assert.equal(resolveCard([LAST], before, 'a'), LAST);
  assert.equal(resolveCard(before, before, 'd'), 'd');
});
test('stack precedes favorites, without entering manual order or displacing a focused book', () => {
  const before = cards(order, books, assigned);
  const after = cards(order, books, loose);
  assert.deepEqual(after, [FIRST, STACK, 'b', 'a', 'd', 'c', RECENT, LAST]);
  assert.equal(resolveCard(after, [], ''), STACK);
  assert.equal(resolveCard(after, [LAST], LAST), STACK);
  assert.equal(resolveCard(after, before, 'c'), 'c');
  assert.equal(resolveCard(before, after, STACK), 'b');
  assert.equal(resolveCard(before, after, 'd'), 'd');
  for (const id of [STACK, RECENT]) {
    assert.equal(toggle(order, id), order);
    assert.equal(reorder(order, books, id, 'b'), order);
  }
});

test('stack follows the full set of loose sheets through transfer, trash and restore', () => {
  const file = () => randomUUID() + '.jpg';
  const book = { name: 'A', prompt: '', color: '#345c53', cover: '' };
  const key = 'b-test';
  let d = saveBook(empty(), key, book);
  const keys = () => {
    const library = view(d);
    return cards(reconcile(none, library.books, []), library.books, collections(library));
  };
  assert.deepEqual(keys(), [FIRST, key, LAST]);
  d = addFrame(d, file(), [file(), file()], false);
  const [left, right] = view(d).ids;
  assert.deepEqual(keys(), [FIRST, STACK, key, RECENT, LAST]);
  d = moveSheets(d, [left], { book: key });
  assert.deepEqual(collections(view(d)), { stack: [right], recent: [left, right] });
  d = moveSheets(d, [right], { trash: true });
  assert.deepEqual(keys(), [FIRST, key, RECENT, LAST]);
  d = moveSheets(d, [right], { trash: false });
  assert.deepEqual(keys(), [FIRST, STACK, key, RECENT, LAST]);
  d = moveSheets(d, [right], { book: key });
  assert.deepEqual(keys(), [FIRST, key, RECENT, LAST]);
  d = moveSheets(d, [left, right], { book: '' });
  assert.deepEqual(collections(view(d)), { stack: [left, right], recent: [left, right] });
  d = moveSheets(d, [left, right], { trash: true });
  assert.deepEqual(keys(), [FIRST, key, LAST]);
});

test('restore slots, old settings and repeated imports', () => {
  const saved = { favorites: ['b', 'missing', 'b', 'a'], others: ['b', 'd', 'c'] };
  const hidden = reconcile(saved, ['a', 'c', 'd'], ['b']);
  assert.deepEqual(hidden, order);
  assert.deepEqual(reconcile(hidden, books, []), order);
  assert.deepEqual(reconcile(null, books, []), { favorites: [], others: books });
  const more = reconcile(order, [...books, 'e'], []);
  assert.deepEqual(reconcile(more, [...books, 'e'], []), more);
  assert.deepEqual(more.others, ['d', 'c', 'e']);
  assert.deepEqual(reconcile(order, ['a', 'd'], []), { favorites: ['a'], others: ['d'] });
});
test('drag only within group, stars move to tail and preserve hidden slots', () => {
  assert.deepEqual(reorder(order, books, 'b', 'a').favorites, ['a', 'b']);
  assert.deepEqual(reorder(order, books, 'c', 'd').others, ['c', 'd']);
  assert.equal(reorder(order, books, 'a', 'c'), order);
  assert.deepEqual(toggle(order, 'a'), { favorites: ['b'], others: ['d', 'c', 'a'] });
  const next = toggle(order, 'c');
  assert.deepEqual(reorder(next, ['b', 'c', 'd'], 'c', 'b').favorites, ['c', 'a', 'b']);
});
test('distance and velocity change one card at most; reversal cancels', () => {
  assert.equal(step(34, 0.15, 380), 0);
  assert.equal(step(-34, -0.9, 380), 1);
  assert.equal(step(134, 0.06, 380), -1);
  assert.equal(step(45, -1, 380), 0);
  assert.equal(step(5, 2, 380), 0);
});
test('recent shares page ids across transfer, repeated import, cover, trash and restore', () => {
  const file = () => randomUUID() + '.jpg';
  const book = { name: 'A', prompt: '', color: '#345c53', cover: '' };
  let d = addFrame(saveBook(empty(), 'b-test', book), file(), [file(), file()], false);
  const ids = view(d).ids;
  assert.deepEqual(recentSheets(view(d)), ids);
  d = moveSheets(d, ids, { book: 'b-test' });
  assert.deepEqual(view(d).group(''), []);
  assert.deepEqual(recentSheets(view(merge(d, d))), ids);
  d = saveBook(d, 'b-test', { ...book, cover: ids[0] });
  assert.deepEqual(recentSheets(view(d)), [ids[1]]);
  d = setBookTrash(d, 'b-test', true);
  assert.deepEqual(recentSheets(view(d)), []);
  d = setBookTrash(d, 'b-test', false);
  assert.deepEqual(recentSheets(view(d)), [ids[1]]);
});

test('paper silhouettes count the whole collection, including hidden matches', () => {
  assert.deepEqual([0, 1, 2, 3, 10, 900].map(layers), [0, 1, 2, 3, 3, 3]);
  const all = ['a', 'b', 'c'];
  const preview = collectionView(STACK, all, 'done', {}, (k) => k === 'b');
  assert.deepEqual(preview.ids, ['b']);
  assert.equal(preview.top, 'b');
  assert.equal(layers(all.length), 3);
});

test('each card opens its remembered page even after new scans, independently for each filter', () => {
  const ids = ['a', 'b', 'c', 'd'];
  const all = ['new', ...ids];
  const positions = {
    'stack/': { top: 'c', ids },
    'recent/': { top: 'd', ids },
    'recent/pending': { top: 'b', ids: ['a', 'b'] },
    'stack/done': { top: 'd', ids: ['c', 'd'] },
  };
  const done = (k: string) => k === 'c' || k === 'd';
  for (const [scope, filter, top] of [
    [STACK, null, 'c'],
    [RECENT, null, 'd'],
    [RECENT, 'pending', 'b'],
    [STACK, 'done', 'd'],
    [STACK, 'pending', 'new'],
  ] as const) {
    const preview = collectionView(scope, all, filter, positions, done);
    assert.equal(preview.top, top);
    assert.deepEqual(preview, collectionView(scope, all, preview.filter, positions, done));
  }
});

test('only a mixed collection has filters, independent of which subset is visible', () => {
  for (const scope of [STACK, RECENT, 'bookb-notes']) {
    for (const filter of [null, 'done', 'pending'] as const) {
      for (const ids of [[], ['a'], ['a', 'b']]) {
        for (const done of [true, false]) {
          const view = collectionView(scope, ids, filter, {}, () => done);
          assert.equal(view.canFilter, false);
          assert.equal(view.filter, null);
          assert.deepEqual(view.ids, ids);
        }
      }
      const view = collectionView(scope, ['a', 'b'], filter, {}, (k) => k === 'b');
      assert.equal(view.canFilter, true);
      assert.equal(view.filter, filter);
      assert.deepEqual(view.ids, filter ? [filter === 'pending' ? 'a' : 'b'] : ['a', 'b']);
    }
  }
});

test('answers change badges, not the filtered deck until a new filter or visit', () => {
  const ids = ['a', 'b', 'c'];
  const positions = {
    'stack/': { top: 'b', ids },
    'stack/pending': { top: 'a', ids: ['a', 'c'] },
  };
  const before = collectionView(STACK, ids, 'pending', positions, (k) => k === 'b');
  const later = (id: string) => id !== 'c';
  assert.deepEqual(collectionView(STACK, [...ids], 'pending', positions, later, before.visit), before);
  assert.deepEqual(
    collectionView(STACK, ids, 'pending', positions, () => true, before.visit),
    before,
  );
  assert.deepEqual(collectionView(STACK, ids, 'done', positions, later, before.visit).ids, ['a', 'b']);
  assert.deepEqual(collectionView(RECENT, ids, 'pending', positions, later, before.visit).ids, ['c']);
  const after = collectionView(STACK, ids, 'pending', positions, () => true);
  assert.equal(after.top, 'b');
  assert.equal(after.filter, null);
  assert.equal(after.canFilter, false);
  assert.deepEqual(after.ids, ids);
});

test('removing the last match immediately returns to the unfiltered position', () => {
  const ids = ['a', 'b', 'c'];
  const positions = { 'stack/': { top: 'b', ids } };
  const done = (id: string) => id !== 'a';
  const before = collectionView(STACK, ids, 'pending', positions, done);
  const after = collectionView(STACK, ['b', 'c'], 'pending', positions, done, before.visit);
  assert.deepEqual(after.ids, ['b', 'c']);
  assert.equal(after.filter, null);
  assert.equal(after.top, 'b');
  assert.equal(after.canFilter, false);
});

test('a removed top sheet falls through to the same surviving neighbor in the card and the deck', () => {
  const positions = { 'recent/': { top: 'b', ids: ['a', 'b', 'c'] } };
  const top = (ids: string[]) => collectionView(RECENT, ids, null, positions, () => false).top;
  assert.equal(top(['a', 'c']), 'c');
  assert.equal(top(['new', 'a']), 'a');
  assert.equal(top(['new']), 'new');
  assert.equal(top([]), '');
});
