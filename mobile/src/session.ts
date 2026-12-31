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
type Inbox = { attempt: string; body: string; book?: string; separate?: boolean; detected?: string };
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
  recoverCaptures?: (knownJson: string) => Promise<string>;
  finishRecoveredCapture?: (name: string) => Promise<void>;
};
type Change = (doc: Archive) => Archive;
type RecoveredCapture = { name: string; pages: string[]; full: boolean };
function validRecovery(item: unknown): item is RecoveredCapture {
  const capture = item as RecoveredCapture | undefined;
  const validName = (name: unknown): name is string =>
    typeof name === 'string' && /^[a-f0-9-]{36}\.(jpg|png)$/.test(name);
  return (
    !!capture &&
    validName(capture.name) &&
    typeof capture.full === 'boolean' &&
    Array.isArray(capture.pages) &&
    capture.pages.length >= 1 &&
    capture.pages.length <= 2 &&
    capture.pages.every(validName) &&
    new Set(capture.pages).size === capture.pages.length &&
    !capture.pages.includes(capture.name) &&
    !(item as { error?: boolean }).error
  );
}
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
        allowNumber: canNumber(state, id),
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
        // Older two-step jobs never authorized the OCR header, even if the lookup was interrupted.
        if (inbox.separate) result.answer.number = inbox.detected ?? '';
        next = applyAnswer(this.doc, job.page, job.version, job.image, result.answer, inbox.book);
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
  private async recoverCaptures(): Promise<boolean> {
    if (!this.native.recoverCaptures && !this.native.finishRecoveredCapture) return false;
    if (!this.native.recoverCaptures || !this.native.finishRecoveredCapture) return true;
    let items: unknown;
    try {
      items = JSON.parse(await this.native.recoverCaptures(JSON.stringify(media(this.doc))));
    } catch {
      return true;
    }
    if (!Array.isArray(items)) return true;
    let warning = false;
    for (const capture of items) {
      if (!validRecovery(capture)) {
        // An unreadable journal is never interpreted as a new page or removed.
        // Continue recovering unrelated, well-formed records.
        warning = true;
        continue;
      }
      try {
        let committed = false;
        for (let n = 0; n < 4; n++) {
          await this.reload();
          if (media(this.doc).includes(capture.name)) {
            // A crash after SQLite commit but before journal receipt is not
            // another capture. Native verifies the archive reference.
            committed = true;
            break;
          }
          if (await this.write(addFrame(this.doc, capture.name, capture.pages, capture.full))) {
            committed = true;
            break;
          }
        }
        if (!committed) throw Error('Не удалось восстановить снимок');
        await this.native.finishRecoveredCapture(capture.name);
      } catch {
        // Leave this record for the next startup, but keep the existing archive
        // usable even when storage or a single journal is damaged.
        warning = true;
      }
    }
    return warning;
  }
  open() {
    return this.serial(async () => {
      await this.reload();
      const recoveryWarning = await this.recoverCaptures();
      // Never run destructive cleanup on an uncertain recovery. Native also
      // recognizes and retains damaged journals independently of this caller.
      if (!recoveryWarning) {
        if (!this.doc.manualTrash) await this.native.clean(false);
        await this.reload();
        await this.native.prune(JSON.stringify(media(this.doc)));
      }
      await this.sync();
      return recoveryWarning;
    });
  }
  refresh(expire = false) {
    return this.serial(async () => {
      if (expire && !this.doc.manualTrash) await this.native.clean(false);
      await this.sync();
    });
  }
  capture(file: string, images: string[], full = false) {
    return this.change((doc) => addFrame(doc, file, images, full), [], true);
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
            now.allowNumber === item.allowNumber &&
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
