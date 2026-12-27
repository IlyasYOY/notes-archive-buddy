// Only the presentation rotates. Never reorder the archive or leave the current filter.
export function neighbor(ids: readonly string[], id: string, step: number) {
  const index = ids.indexOf(id);
  if (index < 0 || ids.length < 2) return undefined;
  return ids[(index + (step % ids.length) + ids.length) % ids.length];
}

// Native drawing order: current, next, two deeper faces, previous.
// At the end of a forward turn the third backing sheet becomes visible.
export function windowIds(ids: readonly string[], id: string, full: boolean) {
  const result = [id];
  if (full) return result;
  for (const step of [1, 2, 3, -1]) {
    const other = neighbor(ids, id, step);
    if (other && !result.includes(other)) result.push(other);
  }
  return result;
}

// Keep the gesture surface stable while individual sheets change shape.
export type Bounds = { width: number; height: number };
export function sheetInsets({ width, height }: Bounds, ratio: number) {
  if (!(ratio > 0) || !Number.isFinite(ratio)) return { top: 0, right: 0 };
  return {
    top: Math.max(0, (height - width / ratio) / 2),
    right: Math.max(0, (width - height * ratio) / 2),
  };
}
