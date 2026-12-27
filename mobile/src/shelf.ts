import type { Library } from './archive';

// Book IDs start with b-. These keys are routes, never archive entities.
export const STACK = 'stack',
  RECENT = 'recent',
  FIRST = 'add-start',
  LAST = 'add-end';
export type Order = { favorites: string[]; others: string[] };

export type Filter = 'pending' | 'done' | null;
export type SystemCover = typeof STACK | typeof RECENT;
export type Previews = Record<SystemCover, string>;

export function layers(count: number) {
  return Math.min(3, count);
}

export type Position = { ids: string[]; top: string };
export function current(position: Position | undefined, ids: string[]) {
  if (!position) return ids[0] ?? '';
  const { top, ids: prev } = position;
  if (ids.includes(top)) return top;
  const i = prev.indexOf(top),
    remaining = new Set(ids);
  return (
    [...prev.slice(i + 1), ...prev.slice(0, i).reverse()].find((id) => remaining.has(id)) ?? ids[0] ?? ''
  );
}

// Carousel and deck must resolve the same position, including a fallback
// to the unfiltered position when leaving an empty filtered deck.
export function collectionView(
  scope: string,
  all: string[],
  filter: Filter,
  positions: Record<string, Position>,
  done: (id: string) => boolean,
  onShelf = false,
) {
  let ids = filter ? all.filter((id) => done(id) === (filter === 'done')) : all;
  if (onShelf && filter && ids.length === 0) {
    filter = null;
    ids = all;
  }
  const location = scope + '/' + (filter ?? '');
  return { ids, filter, location, top: current(positions[location], ids) };
}

export function reconcile(saved: Partial<Order> | null, books: string[], trashed: string[]): Order {
  const missing = new Set([...books, ...trashed]);
  function take(ids?: string[]) {
    return Array.isArray(ids) ? ids.filter((id) => missing.delete(id)) : [];
  }
  const favorites = take(saved?.favorites);
  const others = take(saved?.others);
  return { favorites, others: others.concat([...missing]) };
}

export function toggle(order: Order, id: string): Order {
  const from = order.favorites.includes(id) ? 'favorites' : 'others';
  const to = from === 'favorites' ? 'others' : 'favorites';
  if (!order[from].includes(id)) return order;
  return { ...order, [from]: order[from].filter((k) => k !== id), [to]: [...order[to], id] };
}

// Retain hidden slots so restoring a trashed book also restores its position.
export function reorder(order: Order, visible: string[], id: string, target: string) {
  const group = order.favorites.includes(id) ? 'favorites' : 'others';
  const active = new Set(visible);
  const ids = order[group].filter((k) => active.has(k));
  const a = ids.indexOf(id),
    b = ids.indexOf(target);
  if (a < 0 || b < 0 || a === b) return order;
  ids.splice(a, 1);
  ids.splice(b, 0, id);
  let i = 0;
  return { ...order, [group]: order[group].map((k) => (active.has(k) ? ids[i++] : k)) };
}

export function recentSheets(index: Library) {
  return index.ids.filter((k) => !index.page(k).trash && !index.cover(k));
}

export function collections(index: Library) {
  return { stack: index.group(''), recent: recentSheets(index) };
}

export function cards(order: Order, books: string[], { stack, recent }: ReturnType<typeof collections>) {
  const visible = new Set(books);
  const keys = order.favorites.concat(order.others).filter((k) => visible.has(k));
  if (stack.length) keys.unshift(STACK);
  if (recent.length) keys.push(RECENT);
  return keys.length ? [FIRST, ...keys, LAST] : [LAST];
}

export function resolveCard(keys: string[], previous: string[], id: string) {
  if (keys.length === 1) return LAST;
  if (previous.length <= 1 && (id === LAST || !id)) return keys[1];
  if (keys.includes(id)) return id;
  const at = previous.indexOf(id);
  const active = new Set(keys.slice(1, -1));
  for (let distance = 1; at >= 0 && distance < previous.length; distance++) {
    for (const k of [previous[at + distance], previous[at - distance]]) if (active.has(k)) return k;
  }
  return keys[1];
}

export function step(dx: number, vx: number, width: number) {
  if (Math.abs(dx) < 12) return 0;
  const projected = dx + Math.max(-1.5, Math.min(1.5, vx)) * 95;
  return Math.abs(projected) >= width * 0.23 && projected * dx > 0 ? -Math.sign(dx) : 0;
}
