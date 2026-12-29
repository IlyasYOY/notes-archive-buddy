import {
  addFrame,
  canNumber,
  applyAnswer,
  Archive,
  empty,
  instructions,
  media,
  merge,
  readAnswer,
  InvalidAnswer,
  Outcome,
  project,
  view,
} from './archive';
export type Job = {
  attempt: string;
  page: string;
  version: string;
  image: string;
  model: string;
  message: string;
  state: 'waiting' | 'sending' | 'received' | 'error';
};
export type Diagnostic = {
  attempt: string;
  page: string;
  version: string;
  model: string;
  kind: string;
  code?: string;
  reply?: string;
  http?: number;
  started?: number;
};
export type Queue = {
  diagnostics?: Diagnostic[];
  total: number;
  done: number;
  paused: '' | 'user' | 'key';
  jobs: Job[];
};
export const idle: Queue = { total: 0, done: 0, paused: '', jobs: [] };
type Inbox = { attempt: string; body: string; separate?: boolean; detected?: string };
export type Bridge = {
  load: (rev: number) => Promise<string | null>;
  commit: (
    expected: number,
    doc: string,
    names: string,
    projection: string,
    attempt: string,
    parsed: boolean,
    obsolete: string,
    outcome: string,
    reply: string,
  ) => Promise<number>;
  jobs: () => Promise<string>;
  enqueue: (json: string, revision: number) => Promise<number>;
  control: (resume: boolean) => Promise<void>;
  clean: (all: boolean) => Promise<boolean>;
  prune: (names: string) => Promise<void>;
};
type Change = (doc: Archive) => Archive;
export function statusFor(p: { version: string; answer: { partial: boolean } | null }, job?: Job) {
  if (job?.version === p.version) return job.state === 'received' ? 'sending' : job.state;
  return p.answer ? (p.answer.partial ? 'partial' : 'done') : 'blank';
}
export function canRequest(status: ReturnType<typeof statusFor>, retry = true) {
  return status === 'blank' || (retry && (status === 'error' || status === 'partial'));
}
export function requests(doc: Archive, queue: Queue, ids: string[], retry = false) {
  const state = view(doc),
    active = new Set(state.ids);
  const jobs = new Map(queue.jobs.map((j) => [j.version, j]));
  return [...new Set(ids)].flatMap((id) => {
    const p = state.page(id);
    if (!p || p.trash || !active.has(id)) return [];
    const job = jobs.get(p.version);
    const status = statusFor(p, job);
    if (!canRequest(status, retry)) return [];
    return [
      {
        page: id,
        version: p.version,
        image: p.image,
        turns: p.turns ?? 0,
        book: p.book,
        findNumber: canNumber(state, id),
        options: instructions(state.settings, state.book(p.book)),
        expectedAttempt: status === 'error' ? job?.attempt : undefined,
        expectedReply: p.answer?.partial ? state.heads.get(id + '.answer')?.[0]?.id : undefined,
      },
    ];
  });
}

// A command is applied to the most recent document only inside this lane.
// Camera preparation, prompts and network waits never own the lane.
export class Session {
  private revision = -1;
  private tail = Promise.resolve();
  private doc = empty();
  private queue = idle;
  constructor(
    private native: Bridge,
    private render: (doc: Archive, queue: Queue) => void,
  ) {}
  private serial<T>(run: () => Promise<T>): Promise<T> {
    const result = this.tail.then(run);
    this.tail = result.then(
      () => {},
      () => {},
    );
    return result;
  }
  private async write(
    next: Archive,
    attempt = '',
    parsed = true,
    imported: string[] = [],
    outcome: Outcome = 'OK',
    reply = '',
  ) {
    const names = media(next);
    const keep = new Set(names);
    const obsolete = [...new Set([...media(this.doc), ...imported])].filter((k) => !keep.has(k));
    const revision = await this.native.commit(
      this.revision,
      JSON.stringify(next),
      JSON.stringify(names),
      JSON.stringify(project(next)),
      attempt,
      parsed,
      JSON.stringify(obsolete),
      outcome,
      reply,
    );
    if (revision < 0) return false;
    this.doc = next;
    this.revision = revision;
    return true;
  }
  private async reload() {
    for (let n = 0; n < 4; n++) {
      const data = await this.native.load(this.revision);
      if (data === null) return;
      const saved = JSON.parse(data);
      const raw = saved.json ? JSON.parse(saved.json) : empty();
      const doc = merge(empty(), raw);
      this.revision = saved.revision;
      if (raw.version === 3 && saved.json) {
        this.doc = doc;
        return;
      }
      try {
        if (await this.write(doc)) return;
      } finally {
        if (this.revision === saved.revision) this.revision = -1;
      }
    }
    throw Error('Архив изменился. Повтори действие.');
  }
  private async sync() {
    await this.reload();
    let collisions = 0;
    while (true) {
      const { inbox, ...queue }: Queue & { inbox?: Inbox } = JSON.parse(await this.native.jobs());
      if (!inbox) {
        this.queue = queue;
        this.render(this.doc, queue);
        return;
      }
      const job = queue.jobs.find((j) => j.attempt === inbox.attempt);
      if (!job) throw Error('Нет задания для ответа');
      let outcome: Outcome;
      let next = this.doc;
      let reply = '';
      let parsed = false;
      try {
        const result = readAnswer(inbox.body, job.model);
        outcome = result.outcome;
        // A failed/ambiguous decision must never fall back to the OCR header.
        if (inbox.separate) {
          const n = inbox.detected;
          result.answer.number = typeof n === 'string' && /^[0-9]{1,6}$/.test(n) ? n : '';
        }
        next = applyAnswer(this.doc, job.page, job.version, job.image, result.answer, inbox.separate);
        if (next !== this.doc) reply = next.edits[next.edits.length - 1].id;
        parsed = true;
      } catch (e) {
        if (!(e instanceof InvalidAnswer)) throw e;
        outcome = e.kind;
      }
      if (!(await this.write(next, job.attempt, parsed, [], outcome, reply))) {
        if (++collisions > 3) throw Error('Не удалось обновить архив');
        await this.reload();
      } else this.render(this.doc, queue);
    }
  }
  open() {
    return this.serial(async () => {
      await this.reload();
      if (!this.doc.manualTrash) await this.native.clean(false);
      await this.reload();
      await this.native.prune(JSON.stringify(media(this.doc)));
      await this.sync();
    });
  }
  refresh(expire = false) {
    return this.serial(async () => {
      if (expire && !this.doc.manualTrash) await this.native.clean(false);
      await this.sync();
    });
  }
  capture(file: string, images: string[]) {
    return this.change((doc) => addFrame(doc, file, images, false), [], true);
  }
  change(apply: Change, imported?: string[], isCapture = false) {
    return this.serial(async () => {
      for (let n = 0; n < 4; n++) {
        await this.reload();
        const next = apply(this.doc);
        if (!(await this.write(next, '', true, imported))) continue;
        this.render(next, this.queue);
        // A receipt is for this transaction only. A subsequent, unrelated
        // inbox read must never make a committed camera frame look lost.
        if (isCapture) return next;
        if (imported && !this.doc.manualTrash) await this.native.clean(false);
        await this.sync();
        return this.doc;
      }
      throw Error('Архив изменился. Повтори действие.');
    });
  }
  restore(raw: string) {
    const incoming = JSON.parse(raw);
    const remote = merge(empty(), incoming.library);
    const names = Object.keys(incoming.hashes);
    if (media(remote).some((k) => !Object.prototype.hasOwnProperty.call(incoming.hashes, k)))
      throw Error('В копии отсутствуют изображения');
    return this.change((current) => merge(current, remote), names);
  }
  // A network wait never owns the editing lane. Only a response to this
  // exact revision may be committed. A retry will include any concurrent edit.
  acceptWifi(expected: number, delta: Pick<Archive, 'edits' | 'removed' | 'purged'>, current = () => true) {
    return this.serial(async () => {
      await this.reload();
      if (!current() || this.revision !== expected) return -1;
      if (delta.edits.some((e) => !/^[bpf]-/.test(e.key))) throw Error('Неверный ответ');
      // The Mac has already resolved each head, including explicit restores
      // newer than a purge. Keep local settings outside the shared journal.
      const next = merge(empty(), {
        version: 3,
        manualTrash: true,
        edits: [...this.doc.edits, ...delta.edits],
        removed: delta.removed,
        purged: delta.purged,
      });
      if (view(next).conflicts.some((group) => !group[0].key.startsWith('settings.')))
        throw Error('Конфликт версий');
      if (JSON.stringify(next) !== JSON.stringify(this.doc)) {
        if (!(await this.write(next))) return -1;
        this.render(this.doc, this.queue);
      }
      return this.revision;
    });
  }
  purge() {
    return this.serial(async () => {
      await this.native.clean(true);
      await this.sync();
    });
  }
  request(shown: Archive, ids: string[], retry = false, shownQueue = this.queue) {
    // Use the attempt the user actually saw, including double taps delivered
    // after another worker has already failed a newer request for this scan.
    const items = requests(shown, shownQueue, ids, retry);
    return this.serial(async () => {
      for (let n = 0; n < 4; n++) {
        await this.sync();
        const current = new Map(requests(this.doc, this.queue, ids, retry).map((r) => [r.page, r]));
        const batch = items.filter((item) => {
          const now = current.get(item.page);
          return (
            now &&
            now.version === item.version &&
            now.book === item.book &&
            now.turns === item.turns &&
            now.findNumber === item.findNumber &&
            now.image === item.image &&
            now.expectedAttempt === item.expectedAttempt &&
            now.expectedReply === item.expectedReply
          );
        });
        if (!batch.length) return 0;
        const count = await this.native.enqueue(JSON.stringify(batch), this.revision);
        if (count < 0) continue;
        await this.sync();
        return count;
      }
      throw Error('Архив изменился. Повтори действие.');
    });
  }
  control(resume: boolean) {
    return this.serial(async () => {
      await this.native.control(resume);
      await this.sync();
    });
  }
}
