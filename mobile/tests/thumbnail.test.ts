import test from 'node:test';
import assert from 'node:assert/strict';
import {
  ThumbnailRatios,
  thumbnailSize,
  thumbnailColumns,
  thumbnailGrid,
  thumbnailCell,
} from '../src/thumbnail';

test('compact cover stays two columns, wide portrait and landscape use four', () => {
  assert.equal(thumbnailColumns({ width: 390, height: 820 }), 2);
  assert.equal(thumbnailColumns({ width: 599, height: 820 }), 2);
  assert.equal(thumbnailColumns({ width: 600, height: 820 }), 4);
  assert.equal(thumbnailColumns({ width: 703, height: 780 }), 4);
  assert.equal(thumbnailColumns({ width: 550, height: 350 }), 4);
});

test('actual portrait, landscape, square and extreme aspect ratios fit without crop or padding', () => {
  const slot = { width: 156, height: 210 };
  for (const source of [0.15, 0.75, 1, 1.8, 8])
    for (const turns of [0, 1, 2, 3]) {
      const fit = thumbnailSize(slot, source, turns);
      const oriented = turns % 2 ? 1 / source : source;
      assert.ok(Math.abs(fit.width / fit.height - oriented) < 0.0001);
      assert.ok(fit.width <= slot.width + 0.001 && fit.height <= slot.height + 0.001);
      assert.ok(Math.abs(fit.width - slot.width) < 0.001 || Math.abs(fit.height - slot.height) < 0.001);
    }
  assert.deepEqual(thumbnailSize(slot, 0), thumbnailSize(slot, 0.75));
});

test('tiny screen sizes are gated and extreme photos retain stable hit targets and safe marks', () => {
  assert.equal(thumbnailGrid({ width: 65, height: 40 }), null);
  assert.equal(thumbnailGrid({ width: 703, height: 0 }), null);
  assert.equal(thumbnailColumns({ width: 250, height: 100 }), 2);
  for (const bounds of [
    { width: 216, height: 100 },
    { width: 703, height: 780 },
  ]) {
    const grid = thumbnailGrid(bounds)!;
    const slot = { width: grid.size - 12, height: grid.row - 12 };
    assert.ok(slot.width >= 80 && slot.height >= 48);
    for (const ratio of [0, 0.01, 0.75, 1.6, 100]) {
      const cell = thumbnailCell(slot, ratio);
      assert.ok(cell.issue.right >= 0 && cell.issue.right + 48 <= slot.width);
      assert.ok(cell.issue.top >= 0 && cell.issue.top + 48 <= slot.height);
      if (ratio === 0.01 || ratio === 100) assert.equal(cell.externalMarks, true);
    }
  }
});

test('header batching deduplicates visible files and caches immutable successful headers', async () => {
  const calls: string[][] = [];
  const reader = new ThumbnailRatios(async (names) => {
    calls.push(names);
    return JSON.stringify(Object.fromEntries(names.filter((n) => n !== 'missing').map((n) => [n, 0.75])));
  }, 2);
  assert.deepEqual(
    await Promise.all(['a', 'b', 'a', 'c', 'missing'].map((n) => reader.request(n))),
    [0.75, 0.75, 0.75, 0.75, 0],
  );
  assert.deepEqual(calls, [
    ['a', 'b'],
    ['c', 'missing'],
  ]);
  assert.equal(await reader.request('a'), 0.75);
  assert.equal(await reader.request('missing'), 0);
  assert.deepEqual(calls.at(-1), ['missing']);
});

test('a reopened table reads fresh headers when a restore replaced same-name media', async () => {
  let aspect = 0.75;
  const fetch = async () => JSON.stringify({ same: aspect });
  const table = new ThumbnailRatios(fetch);
  assert.equal(await table.request('same'), 0.75);
  aspect = 1.5;
  assert.equal(await table.request('same'), 0.75);
  assert.equal(await new ThumbnailRatios(fetch).request('same'), 1.5);
});
