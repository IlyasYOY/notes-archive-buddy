// Native emits a capture only after the durable original and page identity are
// verified. Delivery may race with the final receipt or a hidden screen.
export class CaptureFeedback {
  private records = new Map<string, { early: boolean; result: boolean }>();
  private record(name: string) {
    let entry = this.records.get(name);
    if (!entry) {
      entry = { early: false, result: false };
      this.records.set(name, entry);
      if (this.records.size > 64) this.records.delete(this.records.keys().next().value!);
    }
    return entry;
  }
  early(name: string) {
    const entry = this.record(name);
    const fresh = !entry.early && !entry.result;
    entry.early = true;
    return fresh;
  }
  result(name: string, nativeEarly = false) {
    const entry = this.record(name);
    entry.result = true;
    return nativeEarly || entry.early;
  }
}

export type Rect = { x: number; y: number; width: number; height: number };
export function sameRect(a: Rect | null, b: Rect) {
  return a?.x === b.x && a.y === b.y && a.width === b.width && a.height === b.height;
}
export function flightGeometry(preview: Rect, thumbnail: Rect, ratio: number) {
  if (
    !Number.isFinite(ratio) ||
    ratio <= 0 ||
    Math.min(preview.width, preview.height, thumbnail.width, thumbnail.height) <= 0
  )
    return null;
  const width = Math.min(preview.width, preview.height * ratio),
    height = width / ratio;
  const x = preview.x + (preview.width - width) / 2,
    y = preview.y + (preview.height - height) / 2;
  return {
    x,
    y,
    width,
    height,
    dx: thumbnail.x + thumbnail.width / 2 - (x + width / 2),
    dy: thumbnail.y + thumbnail.height / 2 - (y + height / 2),
    scale: Math.min(1, thumbnail.width / width, thumbnail.height / height),
  };
}
