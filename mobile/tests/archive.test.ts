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
  applyAnswer,
  history,
  moveSheets,
  retention,
  project,
  V1,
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

test('general instructions start empty, preserve edits and can be cleared', () => {
  assert.equal(view(empty()).settings.prompt, '');
  const old =
    'Расшифруй страницу блокнота. Верни исходный Markdown без пояснений. Сохраняй язык, диакритику, даты, сокращения, списки Bullet Journal, вложенность, зачёркивания и таблицы. Схемы передавай блоками Mermaid с видимыми связями. Не додумывай пропуски, используй […]. Не восстанавливай год по дате съёмки.';
  const saved = patch(empty(), { settings: { prompt: old } });
  assert.equal(view(saved).settings.prompt, '');
  assert.equal(saved.edits[0].value, old);
  const custom = old + ' Keep dates.';
  const edited = patch(saved, { settings: { prompt: custom } });
  assert.equal(view(edited).settings.prompt, custom);
  const cleared = view(patch(edited, { settings: { prompt: '' } })).settings;
  assert.equal(cleared.prompt, '');
  const base = instructions(cleared).instructions;
  assert.ok(!base.includes(old) && base.includes('NAB|?|page'));
  assert.equal(instructions({ ...defaults, prompt: '  ' }).instructions, base);
  const book = { name: 'Dates', prompt: 'Check dates', color: 'teal', cover: '' };
  assert.equal(instructions(cleared, book).instructions, 'Check dates\n' + base);
});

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
test('correction archives old text, retains the manual number and survives splitting', () => {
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
  assert.equal(view(split).page(left).answer, null);
  assert.equal(history(split, view(split).ids[0]).find((e) => e.answer)?.answer?.text, '## title');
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

function v1(doc: Archive): V1 {
  return { version: 1, edits: doc.edits.map(({ key, id, parents, value }) => ({ key, id, parents, value })) };
}
test('migrate once, preserving identifiers, manual fields, cover and old trash grace period', () => {
  const old = scan(),
    [a, b] = view(old).ids;
  const raw = v1(
    patch(old, {
      'b-cover': { name: 'Test', prompt: '', color: '#112233', cover: a },
      [a]: { book: 'b-cover', manual: '31', answer: response('partial', true) },
      [b]: { trash: true },
    }),
  );
  const migrated = merge(empty(), raw, 1000);
  assert.equal(migrated.version, 3);
  assert.deepEqual(
    migrated.edits.map((e) => e.id),
    raw.edits.map((e) => e.id),
  );
  const state = view(migrated);
  assert.equal(state.cover(a), true);
  assert.equal(state.page(b).trashedAt, 1000);
  assert.equal(state.page(a).answer?.partial, true);
  assert.equal(numberOf(state.page(a)), '31');
  assert.deepEqual(merge(migrated, raw, 99999), migrated);
  assert.deepEqual(merge(empty(), JSON.parse(JSON.stringify(migrated))), migrated);
  assert.equal(view(moveSheets(migrated, [b], { trash: false }, 1000 + retention - 1)).page(b).trash, false);
  assert.throws(() => moveSheets(migrated, [b], { trash: false }, 1000 + retention));
});
test('ambiguous v1 response is accessible without an invented association', () => {
  const doc = scan(),
    [id] = view(doc).ids;
  const first = patch(doc, { [id]: { answer: response('old') } });
  const newer = patch(first, { [id]: { image: image() } });
  const m = merge(empty(), v1(newer));
  assert.equal(view(m).page(id).answer, null);
  assert.deepEqual(
    history(m, id)
      .filter((e) => e.answer)
      .map((e) => [e.image, e.answer?.text]),
    [[undefined, 'old']],
  );
  const known = patch(merge(empty(), v1(first)), { [id]: { image: image() } });
  assert.equal(view(known).page(id).answer, null);
  assert.equal(history(known, id)[0].image, view(first).page(id).image);
});
test('late responses attach to the right version after correction, transfer, trash and resplit', () => {
  const doc = scan(),
    [id, sibling] = view(doc).ids;
  const p = view(doc).page(id);
  const late = (d: Archive) => applyAnswer(d, id, p.version, p.image, response('NAB|42|page\nlate'));
  const corrected = late(patch(doc, { [id]: { image: image() } }));
  assert.equal(view(corrected).page(id).answer, null);
  assert.equal(history(corrected, id)[0].answer?.text, 'late');
  assert.equal(history(corrected, id)[0].answer?.number, '');
  const split = late(addFrame(doc, view(doc).frame(p.frame).original, [image()], false, p.frame));
  const active = view(split).ids[0];
  assert.equal(view(split).page(active).answer, null);
  assert.equal(history(split, active).find((e) => e.answer)?.answer?.text, 'late');
  const inBook = moveSheets(
    patch(doc, { 'b-1': { name: 'Test', prompt: '', color: '#345c53', cover: '' } }),
    [id, sibling],
    { book: 'b-1' },
  );
  const trash = late(moveSheets(inBook, [id, sibling], { trash: true }, 90));
  assert.equal(project(trash).find((r) => r[0] === id)?.[3], 0);
  const restored = moveSheets(trash, [id, sibling], { trash: false }, 100);
  assert.deepEqual(view(restored).group('b-1'), [id, sibling]);
  assert.equal(view(restored).page(id).answer?.text, 'late');
  assert.equal(numberOf(view(restored).page(id)), '');
  assert.equal(view(restored).page(id).version, p.version);
  assert.equal(view(moveSheets(restored, [id], { trash: true }, 120)).page(id).trashedAt, 120);
  assert.deepEqual(applyAnswer(doc, id, p.version, image(), response('wrong')), doc);
});
test('erased leaf stays erased across both archive formats and late replies', () => {
  const doc = scan(),
    [id, sibling] = view(doc).ids;
  const p = view(doc).page(id);
  const purged: Archive = {
    ...doc,
    edits: doc.edits.filter((e) => !e.key.startsWith(id + '.')),
    removed: [id],
  };
  assert.deepEqual(view(merge(purged, doc)).ids, [sibling]);
  assert.deepEqual(view(merge(empty(), purged)).ids, [sibling]);
  assert.deepEqual(merge(merge(empty(), v1(doc)), { ...empty(), removed: [id] }).removed, [id]);
  assert.deepEqual(applyAnswer(purged, id, p.version, p.image, response('never')), purged);
  assert.equal(media(merge(doc, purged)).length, 2);
  assert.throws(() => merge(purged, { ...empty(), removed: ['settings'] }));
  assert.throws(() => patch(purged, { [id]: { book: '' } }));
});

test('purging opposite halves in separate copies retires their common source and old splits', () => {
  const first = scan(),
    [frame] = view(first).frames;
  const doc = addFrame(first, view(first).frame(frame).original, [image(), image()], false, frame);
  const [left, right] = view(doc).ids;
  const erase = (id: string): Archive => ({
    ...doc,
    edits: doc.edits.filter((e) => !e.key.startsWith(id + '.')),
    removed: [id],
  });
  for (const [one, two] of [
    [left, right],
    [right, left],
  ]) {
    const partial = merge(erase(one), doc);
    assert.deepEqual(view(partial).ids, [two]);
    assert.equal(media(partial).length, 4);
    const gone = merge(partial, erase(two));
    assert.deepEqual(media(gone), []);
    assert.deepEqual(new Set(gone.removed), new Set([frame, left, right, ...view(first).ids]));
    assert.deepEqual(merge(gone, doc), gone);
    assert.deepEqual(merge(empty(), gone), gone);
  }
});

test('only a complete page header can supply digits', () => {
  for (const header of [
    'NAB|12|cover',
    'NAB|?|page',
    'NAB|1234567|page',
    'NAB|3.5|page',
    'NAB|1|page ',
    '12',
  ]) {
    assert.equal(response(header + '\nText').number, '');
  }
  assert.equal(response('NAB|123456|page\r\n<empty>').number, '123456');
  assert.equal(response('NAB|007|page\nText').number, '007');
  assert.equal(response('Notes\nNAB|8|page\nText').number, '');
});

test('a late header respects the requested notebook, cover, and synced answer', () => {
  const doc = scan();
  const [id] = view(doc).ids;
  const p = view(doc).page(id);
  const book = 'b-notes';
  const moved = patch(doc, {
    [book]: { name: 'Notes', color: '#345c53', prompt: '', cover: '' },
    [id]: { book },
  });
  const answer = response('NAB|38|page\nText');
  const late = (d: Archive, requested: string, candidate = answer) =>
    view(applyAnswer(d, id, p.version, p.image, candidate, requested)).page(id);
  assert.equal(numberOf(late(moved, book)), '38');
  assert.equal(numberOf(late(moved, '')), '');
  assert.equal(numberOf(late(patch(moved, { [book]: { cover: id } }), book)), '');
  assert.equal(numberOf(late(moved, book, { ...answer, partial: true })), '');
  assert.equal(numberOf(late(moved, book, { ...answer, cover: true })), '');
  for (const number of ['004', '']) {
    const synced = patch(doc, { [id]: { answer: { ...answer, number } } });
    assert.equal(numberOf(late(synced, '')), number);
  }
});

test('a hidden cover keeps its number reserved only in its own notebook', () => {
  const doc = scan();
  const [id, other] = view(doc).ids;
  const p = view(doc).page(id);
  const withCover = patch(doc, {
    'b-notes': { name: 'Notes', color: '#345c53', prompt: '', cover: other },
    [other]: { book: 'b-notes', manual: '7' },
    [id]: { book: 'b-notes' },
  });
  const apply = (d: Archive) =>
    numberOf(view(applyAnswer(d, id, p.version, p.image, response('NAB|007|page\nText'))).page(id));
  assert.equal(apply(withCover), '');
  assert.equal(apply(moveSheets(withCover, [id], { book: '' })), '007');
});
