import test from 'node:test';
import assert from 'node:assert/strict';
import { CaptureFeedback, flightGeometry, sameRect } from '../src/captureFeedback';

test('early feedback is emitted once per file, including a missed native event', () => {
  const state = new CaptureFeedback();
  assert.equal(state.early('a.jpg'), true);
  assert.equal(state.early('a.jpg'), false);
  assert.equal(state.result('a.jpg'), true);
  assert.equal(state.result('b.jpg', true), true);
  assert.equal(state.early('b.jpg'), false);
  assert.equal(state.result('c.jpg'), false);
  assert.equal(state.early('c.jpg'), false);
  assert.equal(state.early('d.jpg'), true);
});

test('flight fits the actual photo and ends at the measured thumbnail center', () => {
  for (const [w, h] of [
    [390, 820],
    [820, 390],
    [750, 750],
  ]) {
    const box = { x: 0, y: 0, width: w, height: h };
    const thumb = { x: 12, y: h - 74, width: 54, height: 62 };
    const g = flightGeometry(box, thumb, 0.75)!;
    assert.ok(g.width <= w && g.height <= h);
    assert.ok(Math.abs(g.x + g.width / 2 + g.dx - (thumb.x + thumb.width / 2)) < 0.001);
    assert.ok(Math.abs(g.y + g.height / 2 + g.dy - (thumb.y + thumb.height / 2)) < 0.001);
    assert.ok(g.width * g.scale <= thumb.width && g.height * g.scale <= thumb.height + 0.001);
    assert.ok(!sameRect(box, { ...box, height: h + 1 }));
  }
  assert.equal(
    flightGeometry({ x: 0, y: 0, width: 0, height: 0 }, { x: 0, y: 0, width: 54, height: 62 }, 0.75),
    null,
  );
});
