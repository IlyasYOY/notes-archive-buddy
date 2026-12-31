import type { Bounds } from './turn';

// Four columns on wide portrait screens as well as landscape. A compact
// Fold cover keeps the original two-column geometry.
export function thumbnailColumns({ width, height }: Bounds) {
  return width >= 600 || (width > height && width >= 400) ? 4 : 2;
}

// An 80dp interior fits independent selection and status marks; skip transient
// zero/tiny layout passes rather than rendering negative/inaccessible cells.
export function thumbnailGrid(bounds: Bounds) {
  const cols = thumbnailColumns(bounds);
  const size = (bounds.width - 32) / cols;
  if (bounds.height <= 0 || size < 92) return null;
  return { cols, size, row: Math.floor(size * 1.32) };
}

// Fixed slots preserve the scroll anchor and transition coordinates while a
// virtual row is entering. Only the photographed sheet has a visible surface.
export function thumbnailSize(slot: Bounds, ratio: number, turns = 0): Bounds {
  const valid = Number.isFinite(ratio) && ratio > 0 ? ratio : 0.75;
  const oriented = turns % 2 !== 0 ? 1 / valid : valid;
  const width = Math.min(slot.width, slot.height * oriented);
  return { width, height: width / oriented };
}

// The entire padded slot is a stable touch target, independent of delayed
// metadata. Very narrow/short photos keep the badges in the slot instead.
export function thumbnailCell(slot: Bounds, ratio: number, turns = 0) {
  const image = thumbnailSize(slot, ratio, turns);
  const externalMarks = image.width < 80 || image.height < 65;
  const issue = externalMarks
    ? { right: 0, top: 0 }
    : {
        right: Math.max(0, Math.min(slot.width - 48, (slot.width - image.width) / 2)),
        top: Math.max(0, Math.min(slot.height - 48, (slot.height - image.height) / 2)),
      };
  return { image, externalMarks, issue };
}

type FetchRatios = (names: string[]) => Promise<string>;
// Header lookups for currently mounted virtual cells are coalesced and bounded.
// Never cache unavailable headers; a later mount can retry after a sync/import.
export class ThumbnailRatios {
  private cache = new Map<string, number>();
  private pending = new Map<string, { promise: Promise<number>; resolve: (value: number) => void }>();
  private queue = new Set<string>();
  private scheduled = false;
  constructor(
    private fetch: FetchRatios,
    private batchSize = 128,
  ) {}
  peek(name: string) {
    return this.cache.get(name);
  }
  request(name: string): Promise<number> {
    const known = this.peek(name);
    if (known !== undefined) return Promise.resolve(known);
    const existing = this.pending.get(name);
    if (existing) return existing.promise;
    let resolve!: (value: number) => void;
    const promise = new Promise<number>((done) => {
      resolve = done;
    });
    this.pending.set(name, { promise, resolve });
    this.queue.add(name);
    if (!this.scheduled) {
      this.scheduled = true;
      setTimeout(() => void this.flush(), 0);
    }
    return promise;
  }
  private async flush() {
    while (this.queue.size) {
      const names = [...this.queue].slice(0, this.batchSize);
      names.forEach((name) => this.queue.delete(name));
      let values: Record<string, unknown> = {};
      try {
        values = JSON.parse(await this.fetch(names)) ?? {};
      } catch {
        /* stable placeholder for this mount */
      }
      for (const name of names) {
        const ratio = values[name];
        const valid = typeof ratio === 'number' && Number.isFinite(ratio) && ratio > 0 ? ratio : 0;
        if (valid) {
          this.cache.set(name, valid);
          if (this.cache.size > 4096) this.cache.delete(this.cache.keys().next().value!);
        }
        this.pending.get(name)?.resolve(valid);
        this.pending.delete(name);
      }
    }
    this.scheduled = false;
  }
}
