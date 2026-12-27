import test from 'node:test';
import assert from 'node:assert/strict';
import { neighbor, sheetInsets, windowIds } from '../src/turn';

test('circular navigation stays in the current collection', () => {
  assert.equal(neighbor([], '', 1), undefined);
  assert.equal(neighbor(['A'], 'A', -1), undefined);
  const ids = Object.freeze(['A', 'C', 'D']);
  assert.equal(neighbor(ids, 'B', 1), undefined);
  assert.equal(neighbor(ids, 'A', -1), 'D');
  assert.equal(neighbor(ids, 'D', 1), 'A');
  assert.deepEqual(windowIds(ids, 'D', false), ['D', 'A', 'C']);
});

test('layers are unique and bounded for both directions, even on two sheets', () => {
  for (const size of [2, 3, 4, 5, 106]) {
    const ids = Array.from({ length: size }, (_, i) => String(i));
    for (const direction of [1, -1]) {
      let top = ids[0];
      const visited = new Set<string>();
      for (let i = 0; i < size; i++) {
        visited.add(top);
        for (const full of [true, false]) {
          const faces = windowIds(ids, top, full);
          if (full) {
            assert.deepEqual(faces, [top]);
            continue;
          }
          assert.equal(faces.length, Math.min(size, 5));
          assert.equal(new Set(faces).size, faces.length);
          assert.equal(faces[1], neighbor(ids, top, 1));
          assert.equal(faces.at(-1), neighbor(ids, top, -1));
        }
        top = neighbor(ids, top, direction)!;
      }
      assert.equal(visited.size, size);
      assert.equal(top, ids[0]);
    }
  }
});

test('stack fits the whole scan in either orientation without stretching', () => {
  const bounds = { width: 360, height: 480 };
  assert.deepEqual(sheetInsets(bounds, 0.625), { top: 0, right: 30 });
  assert.deepEqual(sheetInsets(bounds, 1 / 0.625), { top: 127.5, right: 0 });
  assert.deepEqual(sheetInsets(bounds, 0.75), { top: 0, right: 0 });
  for (const ratio of [0, NaN, Infinity, -1]) {
    assert.deepEqual(sheetInsets(bounds, ratio), { top: 0, right: 0 });
  }
});

test('each layer stays centred and touches one pair of edges after resize', () => {
  for (const bounds of [
    { width: 310.125, height: 421.939 },
    { width: 168, height: 228 },
  ]) {
    for (const ratio of [0.64, 1, 1.6, 0.735, 2.2, 0.31]) {
      const { top, right } = sheetInsets(bounds, ratio);
      assert.equal(Math.min(top, right), 0);
      const width = bounds.width - 2 * right,
        height = bounds.height - 2 * top;
      assert.ok(Math.abs(width / height - ratio) < 1e-6);
    }
  }
});
