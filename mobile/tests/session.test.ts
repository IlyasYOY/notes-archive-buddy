import test from 'node:test';
import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import {
  automaticNumber,
  numberOf,
  addFrame,
  empty,
  merge,
  patch,
  view,
  history,
  media,
  moveSheets,
} from '../src/archive';
import { Session, Bridge, idle, Job, requests, statusFor } from '../src/session';

const img = () => randomUUID() + '.png';
const initial = () => addFrame(empty(), img(), [img(), img()], false);
const payload = JSON.stringify({
  status: 'completed',
  output: [{ type: 'message', content: [{ type: 'output_text', text: 'NAB|22|page\n## Lake' }] }],
});
class Mock implements Bridge {
  revision = 5;
  calls = 0;
  jobsSent: (Job & { book?: string })[] = [];
  separate = false;
  detected?: unknown;
  body = '';
  collide = false;
  failCommit = false;
  constructor(public doc = initial()) {}
  async load(rev: number) {
    return rev === this.revision
      ? null
      : JSON.stringify({ revision: this.revision, json: JSON.stringify(this.doc) });
  }
  async jobs() {
    return JSON.stringify({
      ...idle,
      jobs: this.jobsSent,
      inbox: this.body
        ? {
            attempt: 'try',
            body: this.body,
            book: this.jobsSent[0].book,
            separate: this.separate,
            detected: this.detected,
          }
        : undefined,
    });
  }
  async commit(
    expected: number,
    json: string,
    _names: string,
    _projection: string,
    attempt: string,
    parsed: boolean,
  ) {
    if (this.collide) {
      this.collide = false;
      this.doc = patch(this.doc, { [view(this.doc).ids[1]]: { manual: '88' } });
      this.revision++;
    }
    if (this.revision !== expected) return -1;
    if (this.failCommit) throw Error('storage full');
    this.doc = merge(empty(), JSON.parse(json));
    if (attempt) {
      assert.equal(attempt, 'try');
      this.body = '';
      if (parsed) this.jobsSent = [];
      else this.jobsSent[0].state = 'error';
    }
    return ++this.revision;
  }
  async enqueue(json: string, revision: number) {
    assert.equal(revision, this.revision);
    const data = JSON.parse(json);
    this.calls += data.length;
    this.jobsSent = data.map((x: Job) => ({ ...x, attempt: 'try', model: 'mock', state: 'sending' }));
    return data.length;
  }
  async prune() {}
  async control() {}
  async clean() {
    return false;
  }
}
type Recovery = { name: string; pages: string[]; full: boolean };
class RecoveryMock extends Mock {
  journal: (Recovery | { name: string; error: true })[] = [];
  finished: string[] = [];
  prunes = 0;
  failReceipt = false;
  override async prune() {
    this.prunes++;
  }
  async recoverCaptures(knownJson: string) {
    assert.deepEqual(JSON.parse(knownJson), media(this.doc));
    return JSON.stringify(this.journal);
  }
  async finishRecoveredCapture(name: string) {
    assert.ok(media(this.doc).includes(name));
    if (this.failReceipt) throw Error('receipt interrupted');
    this.finished.push(name);
    this.journal = this.journal.filter((capture) => capture.name !== name);
  }
}
const recovery = (full = false): Recovery => ({ name: randomUUID() + '.jpg', pages: [img()], full });

test('startup recovers a durable capture once before pruning, including CAS collision', async () => {
  const db = new RecoveryMock();
  const captured = recovery();
  const previous = view(db.doc).ids.slice();
  db.journal = [captured];
  db.collide = true;
  await new Session(db, () => {}).open();
  assert.equal(view(db.doc).ids.length, 3);
  assert.ok(previous.every((id) => view(db.doc).ids.includes(id)));
  assert.deepEqual(db.finished, [captured.name]);
  assert.equal(db.prunes, 1);
  assert.ok(media(db.doc).includes(captured.pages[0]));
  assert.equal(db.calls, 0);
  await new Session(db, () => {}).open();
  assert.equal(view(db.doc).ids.length, 3);
});

test('startup interrupted after commit recognizes an existing source and finishes journal without duplicating', async () => {
  const db = new RecoveryMock();
  const captured = recovery(true);
  db.journal = [captured];
  db.failReceipt = true;
  assert.equal(await new Session(db, () => {}).open(), true);
  assert.equal(db.prunes, 0);
  assert.equal(db.journal.length, 1);
  assert.equal(view(db.doc).ids.length, 3);
  db.failReceipt = false;
  await new Session(db, () => {}).open();
  assert.equal(view(db.doc).ids.length, 3);
  const archive = view(db.doc),
    page = archive.ids.find((id) => archive.page(id).image === captured.pages[0])!;
  assert.equal(archive.frame(archive.page(page).frame).full, true);
  assert.deepEqual(db.finished, [captured.name]);
  assert.equal(db.prunes, 1);
});

test('failed recovery commit leaves the journal and skips destructive pruning until retry', async () => {
  const db = new RecoveryMock();
  const captured = recovery();
  db.journal = [captured];
  db.failCommit = true;
  const session = new Session(db, () => {});
  assert.equal(await session.open(), true);
  assert.equal(db.prunes, 0);
  assert.equal(db.finished.length, 0);
  assert.deepEqual(db.journal, [captured]);
  assert.equal(view(db.doc).ids.length, 2);
  db.failCommit = false;
  await session.open();
  assert.equal(view(db.doc).ids.length, 3);
  assert.equal(db.journal.length, 0);
  assert.equal(db.prunes, 1);
});

test('damaged journal does not block archive startup or unrelated valid recovery', async () => {
  const db = new RecoveryMock();
  const valid = recovery();
  const bad = { name: randomUUID() + '.jpg', error: true as const };
  const before = view(db.doc).ids.slice();
  db.journal = [bad, valid];
  let rendered = 0;
  const warning = await new Session(db, (doc) => {
    rendered = view(doc).ids.length;
  }).open();
  assert.equal(warning, true);
  assert.equal(rendered, 3);
  assert.ok(before.every((id) => view(db.doc).ids.includes(id)));
  assert.ok(media(db.doc).includes(valid.pages[0]));
  assert.deepEqual(db.finished, [valid.name]);
  assert.deepEqual(db.journal, [bad]);
  assert.equal(db.prunes, 0);
  assert.equal(await new Session(db, () => {}).open(), true);
  assert.equal(view(db.doc).ids.length, 3);
});

test('CAS replays a command after a concurrent edit, subsequent operations see the latest document', async () => {
  const db = new Mock();
  const [id, other] = view(db.doc).ids;
  const session = new Session(db, () => {});
  await session.open();
  db.collide = true;
  await Promise.all([
    session.change((d) => patch(d, { [id]: { manual: '23' } })),
    session.change((d) => addFrame(d, img(), [img()], false)),
  ]);
  const a = view(db.doc);
  assert.equal(a.page(other).manual, '88');
  assert.equal(a.page(id).manual, '23');
  assert.equal(a.ids.length, 3);
});
test('events and duplicate gestures never repeat a dispatched request, inbox survives failed commit', async () => {
  const db = new Mock(),
    session = new Session(db, () => {});
  const [id] = view(db.doc).ids;
  await session.open();
  await Promise.all([session.request(db.doc, [id, id]), session.request(db.doc, [id])]);
  assert.equal(db.calls, 1);
  db.body = payload;
  db.failCommit = true;
  await assert.rejects(session.refresh());
  assert.equal(db.body, payload);
  db.failCommit = false;
  await Promise.all([session.refresh(), session.refresh(), session.refresh(true)]);
  assert.equal(view(db.doc).page(id).answer?.text, '## Lake');
  assert.equal(db.calls, 1);
  assert.equal(db.body, '');
  assert.equal(view(db.doc).page(id).answer?.number, '22');
  assert.equal(await session.request(db.doc, [id]), 0);
  assert.equal(history(db.doc, id).length, 0);
});
test('correction and replacement while sending, stale commands, partial and error retries', async () => {
  const db = new Mock(),
    session = new Session(db, () => {});
  const shown = db.doc;
  const [id, other] = view(shown).ids;
  await session.open();
  await session.request(shown, [id]);
  await session.change((d) => patch(d, { [id]: { image: img() }, [other]: { image: img() } }));
  db.body = payload;
  await session.refresh();
  assert.equal(view(db.doc).page(id).answer, null);
  assert.equal(history(db.doc, id)[0].answer?.text, '## Lake');
  assert.equal(await session.request(shown, [other]), 0);
  await session.request(db.doc, [other]);
  db.body = 'broken';
  await session.refresh();
  assert.equal(db.jobsSent[0].state, 'error');
  assert.equal(await session.request(db.doc, [other]), 0);
  assert.equal(await session.request(db.doc, [other], true), 1);
  db.body = payload.replace('completed', 'incomplete');
  await session.refresh();
  assert.equal(statusFor(view(db.doc).page(other)), 'partial');
  assert.equal(await session.request(db.doc, [other]), 0);
  assert.equal(await session.request(db.doc, [other], true), 1);
});
test('only explicitly requested current pages, original per-book prompt and model', () => {
  const doc = initial(),
    [id, other] = view(doc).ids;
  const library = moveSheets(
    patch(doc, {
      settings: { fast: true, effort: 'low', prompt: 'archive' },
      'b-1': { color: 'blue', name: 'Notebook', prompt: 'notebook', cover: '' },
      [id]: { book: 'b-1' },
    }),
    [other],
    { trash: true },
  );
  const batch = requests(library, idle, [id, id, other, 'p-missing']);
  assert.equal(batch.length, 1);
  assert.equal(batch[0].options.model, 'gpt-6-luna');
  assert.equal(batch[0].options.service_tier, 'fast');
  assert.equal(batch[0].options.reasoning.effort, 'low');
  assert.match(batch[0].options.instructions, /archive\nnotebook/);
});

test('camera receipt does not wait for the inbox or retry a committed spread', async () => {
  const db = new Mock(),
    session = new Session(db, () => {});
  await session.open();
  db.jobs = async () => {
    throw Error('inbox unreachable');
  };
  const saved = await session.capture(img(), [img(), img()]);
  assert.equal(view(saved).ids.length, 4);
  assert.equal(db.calls, 0);
  db.failCommit = true;
  await assert.rejects(session.capture(img(), [img()]), /storage full/);
  assert.equal(view(db.doc).ids.length, 4);
});

test('explicitly retaining a camera photo creates exactly one full frame without requesting text', async () => {
  const db = new Mock(),
    session = new Session(db, () => {});
  await session.open();
  const original = img(),
    image = img();
  const saved = await session.capture(original, [image], true);
  const a = view(saved);
  const page = a.ids.map((id) => a.page(id)).find((p) => p.image === image);
  assert.ok(page);
  assert.equal(a.ids.length, 3);
  assert.equal(a.frame(page.frame).original, original);
  assert.equal(a.frame(page.frame).full, true);
  assert.equal(a.frame(page.frame).active.length, 1);
  assert.equal(db.calls, 0);
});

test('old tap cannot replace a newer failed attempt for the same scan', async () => {
  const db = new Mock(),
    session = new Session(db, () => {});
  const [id] = view(db.doc).ids;
  const p = view(db.doc).page(id);
  const first: Job = {
    page: id,
    version: p.version,
    image: p.image,
    attempt: 'failed1',
    state: 'error',
    message: '',
    model: 'mock',
  };
  const shown = { ...idle, jobs: [first] };
  db.jobsSent = shown.jobs;
  await session.open();
  assert.equal(requests(db.doc, shown, [id], true)[0].expectedAttempt, first.attempt);
  db.jobsSent = [{ ...first, attempt: 'failed2' }];
  assert.equal(await session.request(db.doc, [id], true, shown), 0);
  assert.equal(await session.request(db.doc, [id], true, idle), 0);
  assert.equal(db.calls, 0);
  const current = { ...idle, jobs: db.jobsSent };
  assert.equal(await session.request(db.doc, [id], true, current), 1);
  db.jobsSent = [{ ...first, attempt: 'failed3' }];
  assert.equal(await session.request(db.doc, [id], true, current), 0);
  assert.equal(db.calls, 1);
});

test('revalidate partial edit and scan/version on revision conflict, keep the chosen per-book settings', async () => {
  const db = new Mock(),
    session = new Session(db, () => {});
  const [id, other] = view(db.doc).ids;
  const text = { text: 'First', partial: true, model: 'mock', number: '', cover: false };
  db.doc = patch(db.doc, {
    [id]: { answer: text },
    [other]: { book: 'b-1' },
    'b-1': { name: 'Слова', prompt: 'First intent', color: 'blue', cover: '' },
  });
  await session.open();
  const before = db.doc;
  const oldHead = view(before).heads.get(id + '.answer')?.[0].id;
  const enqueue = db.enqueue.bind(db);
  let changed = false;
  db.enqueue = async (json, rev) => {
    const batch = JSON.parse(json);
    if (!changed) {
      assert.equal(batch[0].expectedReply, oldHead);
      db.doc = patch(db.doc, {
        [id]: { answer: { ...text, text: 'Replacement' } },
        'b-1': { prompt: 'Another prompt' },
      });
      db.revision++;
      changed = true;
      return -1;
    }
    assert.deepEqual(
      batch.map((j: Job) => j.page),
      [other],
    );
    assert.match(batch[0].options.instructions, /First intent/);
    assert.doesNotMatch(batch[0].options.instructions, /Another prompt/);
    return enqueue(json, rev);
  };
  assert.equal(await session.request(before, [id, id, other], true), 1);
  assert.equal(await session.request(before, [id], true), 0);
  assert.equal(view(db.doc).page(id).answer?.text, 'Replacement');
  assert.equal(db.calls, 1);
});

test('mixed command skips completed, stale, waiting, sending, received and trashed pages', () => {
  let doc = initial();
  for (let i = 0; i < 5; i++) doc = addFrame(doc, img(), [img(), img()], false);
  const ids = view(doc).ids;
  const text = { text: 'text', model: 'mock', partial: true, number: '', cover: false };
  doc = patch(doc, {
    [ids[7]]: { answer: text },
    [ids[10]]: { answer: { ...text, partial: false } },
    [ids[11]]: { trash: true },
  });
  const a = view(doc);
  const make = (n: number, state: Job['state']): Job => ({
    attempt: 'try-' + n,
    page: ids[n],
    version: a.page(ids[n]).version,
    image: a.page(ids[n]).image,
    model: 'mock',
    state,
    message: '',
  });
  for (const live of ['sending', 'received'] as const) {
    const queue = { ...idle, jobs: [make(5, 'error'), make(6, 'error'), make(8, live), make(9, 'waiting')] };
    const batch = requests(doc, queue, [...ids, ...ids], true);
    assert.deepEqual(
      batch.map((x) => x.page),
      ids.slice(0, 8),
    );
    assert.equal(batch[5].expectedAttempt, 'try-5');
    assert.equal(batch[7].expectedReply, a.heads.get(ids[7] + '.answer')?.[0].id);
  }
});

test('Wi-Fi accepts a delta once, keeps local settings and rejects stale or foreign data', async () => {
  const local = new Mock(patch(initial(), { settings: { prompt: 'Only here' } }));
  const session = new Session(local, () => {});
  await session.open();
  const v = local.revision;
  const first = view(local.doc).ids[0];
  const next = patch(local.doc, { [first]: { manual: '14' } }, 105);
  const delta = { edits: next.edits.slice(-1), removed: [], purged: {} };
  assert.equal(await session.acceptWifi(v, delta, () => false), -1);
  assert.equal(local.revision, v);
  assert.equal(await session.acceptWifi(v, delta), v + 1);
  assert.equal(view(local.doc).page(first).manual, '14');
  assert.equal(view(local.doc).settings.prompt, 'Only here');
  assert.equal(local.doc.manualTrash, true);
  assert.equal(await session.acceptWifi(v, delta), -1);
  assert.equal(await session.acceptWifi(v + 1, delta), v + 1);
  const bad = patch(empty(), { settings: { prompt: 'wrong' } });
  await assert.rejects(session.acceptWifi(v + 1, bad));
  assert.equal(local.revision, v + 1);
  assert.equal(view(local.doc).settings.prompt, 'Only here');
});

test('shared trash has no 30 day deadline, even after an old archive is imported', () => {
  const doc = initial();
  const key = view(doc).ids[0];
  const deleted = moveSheets(doc, [key], { trash: true }, 100);
  const shared = merge({ ...deleted, manualTrash: true }, doc);
  const later = 100 + 31 * 86400000;
  const restored = moveSheets(shared, [key], { trash: false }, later);
  assert.equal(view(restored).page(key).trash, false);
  assert.equal(restored.edits.at(-1)?.stamp, later);
  const cleared = merge(empty(), { ...deleted, removed: [key], purged: { [key]: later }, manualTrash: true });
  assert.equal(merge(cleared, doc).purged?.[key], later);
});

test('only validated Decisions digits reach a matching scan, never the OCR header on an abstention', async () => {
  for (const candidate of [null, undefined, '', ' 9', 9, '1.5', '1234567', '42\n', '0038']) {
    const db = new Mock(),
      session = new Session(db, () => {});
    const ids = view(db.doc).ids;
    await session.open();
    await session.request(db.doc, [ids[0]]);
    db.separate = true;
    db.detected = candidate;
    db.body = payload;
    await session.refresh();
    const restored = view(merge(empty(), JSON.parse(JSON.stringify(db.doc))));
    const p = restored.page(ids[0]);
    assert.equal(p.answer?.text, '## Lake');
    assert.equal(numberOf(p), candidate === '0038' ? '0038' : '');
    assert.equal(automaticNumber(p), candidate === '0038');
    assert.deepEqual(restored.ids, ids);
  }
});

test('manual override, clearing, replacement or trash during recognition wins on replay', async () => {
  for (const change of [{ manual: '' }, { manual: '42' }, { image: img() }, { trash: true }]) {
    const db = new Mock(),
      session = new Session(db, () => {});
    await session.open();
    const [id] = view(db.doc).ids;
    await session.request(db.doc, [id]);
    await session.change((d) => patch(d, { [id]: change }));
    db.body = payload;
    await session.refresh();
    const p = view(db.doc).page(id);
    assert.equal(automaticNumber(p), false);
    assert.equal(numberOf(p), change.manual ?? '');
    assert.ok(!p.answer?.number);
  }
  const db = new Mock(),
    session = new Session(db, () => {});
  await session.open();
  const [, id] = view(db.doc).ids;
  await session.request(db.doc, [id]);
  db.collide = true;
  db.body = payload;
  await session.refresh();
  assert.equal(numberOf(view(db.doc).page(id)), '88');
  assert.equal(view(db.doc).page(id).answer?.number, '');
});

test('partial retry keeps existing automatic number and manual confirmation disables automatic badge', async () => {
  const db = new Mock(),
    session = new Session(db, () => {});
  await session.open();
  const [id] = view(db.doc).ids;
  await session.change((d) =>
    patch(d, {
      [id]: { answer: { model: 'old', partial: true, cover: false, number: '7', text: 'fragment' } },
    }),
  );
  assert.equal(requests(db.doc, idle, [id], true)[0].allowNumber, false);
  await session.request(db.doc, [id], true);
  db.body = payload;
  await session.refresh();
  assert.equal(numberOf(view(db.doc).page(id)), '7');
  assert.equal(automaticNumber(view(db.doc).page(id)), true);
  for (const manual of ['7', '10', '']) {
    await session.change((d) => patch(d, { [id]: { manual } }));
    const p = view(merge(empty(), db.doc)).page(id);
    assert.equal(numberOf(p), manual);
    assert.equal(automaticNumber(p), false);
  }
});

test('a number already in this notebook, cover, or an explicitly cleared number is excluded', async () => {
  const db = new Mock(),
    session = new Session(db, () => {});
  await session.open();
  const [id, other] = view(db.doc).ids;
  const book = 'b-notes';
  await session.change((d) =>
    patch(d, {
      [book]: { name: 'Notes', color: '#345c53', prompt: '', cover: other },
      [id]: { book },
      [other]: { book, manual: '7' },
    }),
  );
  assert.equal(requests(db.doc, idle, [other])[0].allowNumber, false);
  await session.change((d) => patch(d, { [book]: { cover: '' }, [id]: { manual: '' } }));
  assert.equal(requests(db.doc, idle, [id])[0].allowNumber, false);
  await session.change((d) => patch(d, { [id]: { manual: null } }));
  await session.request(db.doc, [id]);
  db.body = payload.replace('|22|', '|007|');
  await session.refresh();
  assert.equal(numberOf(view(db.doc).page(id)), '');
  assert.equal(numberOf(view(db.doc).page(other)), '7');
  assert.deepEqual(view(db.doc).group(book), [id, other]);
});

test('opening and syncing a legacy OCR answer never queues a lookup or overrides an edit', async () => {
  const db = new Mock();
  db.separate = false; // receipt waiting from the original single-request client
  const [id] = view(db.doc).ids;
  const session = new Session(db, () => {});
  await session.open();
  await session.request(db.doc, [id]);
  db.body = payload;
  await session.refresh();
  assert.equal(numberOf(view(db.doc).page(id)), '22');
  assert.equal(automaticNumber(view(db.doc).page(id)), true);
  const reopened = new Session(db, () => {});
  await reopened.open();
  assert.equal(await reopened.request(db.doc, [id], true), 0);
  const local = patch(db.doc, { [id]: { manual: '14' } });
  await reopened.acceptWifi(db.revision, {
    edits: local.edits.slice(db.doc.edits.length),
    removed: [],
    purged: {},
  });
  assert.equal(numberOf(view(db.doc).page(id)), '14');
  assert.equal(automaticNumber(view(db.doc).page(id)), false);
  assert.equal(db.calls, 1);
});

test('sync during OCR protects manual numbers and explicit clears from either generation', async () => {
  for (const separate of [false, true]) {
    for (const manual of ['17', '']) {
      const db = new Mock();
      const session = new Session(db, () => {});
      await session.open();
      const [id] = view(db.doc).ids;
      await session.request(db.doc, [id]);
      const remote = patch(db.doc, { [id]: { manual } });
      await session.acceptWifi(db.revision, {
        edits: remote.edits.slice(db.doc.edits.length),
        removed: [],
      });
      db.separate = separate;
      db.detected = '0038';
      db.body = payload;
      await session.refresh();
      const p = view(db.doc).page(id);
      assert.equal(numberOf(p), manual);
      assert.equal(p.answer?.number, '');
      assert.equal(p.answer?.text, '## Lake');
      assert.equal(db.calls, 1);
    }
  }
});
