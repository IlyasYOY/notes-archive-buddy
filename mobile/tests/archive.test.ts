import test from 'node:test';
import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import {
  Archive,
  addFrame,
  defaults,
  empty,
  instructions,
  media,
  merge,
  numberOf,
  parseAnswer,
  patch,
  previous,
  view,
} from '../src/archive';
const image = () => randomUUID() + '.png';
const scan = (doc: Archive = empty()) => addFrame(doc, image(), [image(), image()], false);
const response = (raw: string, partial = false) =>
  parseAnswer(
    JSON.stringify({
      status: partial ? 'incomplete' : 'completed',
      output: [{ type: 'message', content: [{ type: 'output_text', text: raw }] }],
    }),
    defaults.model,
  );

test('a spread is one source, with independent pages, transfers, covers and trash', () => {
  const doc = scan(),
    [left, right] = view(doc).ids;
  assert.equal(media(doc).length, 3);
  const moved = patch(doc, {
    'b-1': { name: 'Notes', color: 'teal', cover: left, prompt: '' },
    [left]: { book: 'b-1' },
  });
  assert.deepEqual(view(moved).group(''), [right]);
  assert.deepEqual(view(moved).group('b-1'), []);
  assert.throws(() => addFrame(moved, image(), [image()], false, view(doc).page(left).frame));
  assert.deepEqual(view(patch(moved, { 'b-1': { cover: '' } })).group('b-1'), [left]);
  assert.deepEqual(view(patch(moved, { [right]: { trash: true } })).group(''), []);
});
test('correction retains text and manual number, splitting keeps previous versions', () => {
  const doc = scan(),
    [left, right] = view(doc).ids;
  const before = patch(doc, { [left]: { manual: '10', answer: response('NAB|99|page\n## title') } });
  const fixed = patch(before, { [left]: { image: image() } });
  const page = view(fixed).page(left);
  assert.equal(numberOf(page), '10');
  assert.equal(numberOf({ ...page, manual: '' }), '');
  assert.deepEqual(view(fixed).page(right), view(doc).page(right));
  const split = addFrame(
    fixed,
    view(fixed).frame(page.frame).original,
    [image(), image()],
    false,
    page.frame,
  );
  for (const k of view(split).ids) {
    assert.deepEqual(previous(split, k), [left, right]);
    assert.equal(view(split).page(k).answer, null);
    assert.equal(numberOf(view(split).page(k)), '');
  }
  assert.equal(view(split).page(left).answer?.text, '## title');
  assert.equal(media(split).length, 6);
});
test('100 + 10, repeat restore preserves edits without duplicates', () => {
  let base = empty();
  for (let i = 0; i < 50; i++) base = scan(base);
  const first = view(base).ids[0];
  let local = patch(base, { [first]: { manual: '17' } });
  for (let i = 0; i < 5; i++) local = scan(local);
  const restored = merge(merge(local, base), base);
  assert.equal(view(restored).ids.length, 110);
  assert.equal(numberOf(view(restored).page(first)), '17');
  assert.deepEqual(merge(empty(), restored), local);
});
test('compatible changes commute, resolving two revisions dominates stale copies', () => {
  const common = scan(),
    [id] = view(common).ids;
  const a = patch(common, { [id]: { manual: '42' } }),
    b = patch(common, { [id]: { manual: '43', trash: true } });
  const both = merge(a, b);
  assert.equal(view(both).page(id).trash, true);
  assert.equal(view(both).conflicts.length, 1);
  const done = patch(both, { [id]: { manual: '43' } });
  assert.equal(view(merge(merge(done, a), b)).conflicts.length, 0);
  assert.equal(numberOf(view(merge(a, done)).page(id)), '43');
});
test('corrupt data cannot overwrite media or local state', () => {
  const d = scan();
  assert.throws(() => merge(d, { version: 1, edits: [{ ...d.edits[0], value: '../key' }] }));
  assert.throws(() => merge(d, { version: 1, edits: [{ ...d.edits[0], value: image() }] }));
  assert.throws(() => merge(empty(), { version: 1, edits: d.edits.slice(1) }));
  assert.equal(view(d).ids.length, 2);
});
test('raw markdown and metadata, no guessing from content', () => {
  const md = '## Mayo\n\n- [x] leer\n\n\`\`\`mermaid\nA --> B\n\`\`\`'.replaceAll('\\\u0060', '\u0060');
  const a = response('NAB|12|page\n' + md);
  assert.equal(a.number, '12');
  assert.equal(a.text, md);
  assert.equal(response('NAB|?|cover\n<empty>').cover, true);
  assert.equal(response('12.11.2026').number, '');
  assert.equal(response('NAB|12|page\nhalf', true).number, '');
  assert.throws(() => response(''));
  assert.equal(instructions(defaults).store, false);
  assert.equal(instructions(defaults).service_tier, 'default');
  assert.equal(instructions(defaults).model, 'gpt-6-luna');
});
