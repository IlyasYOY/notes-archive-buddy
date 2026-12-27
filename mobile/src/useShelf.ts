import { useEffect, useMemo, useRef, useState } from 'react';
import type { Library } from './archive';
import { native } from './ui';
import { fail } from './useArchive';
import { cards, collections, Order, reconcile, resolveCard } from './shelf';

function initialOrder(): Order {
  try {
    return JSON.parse(native.shelfOrder) ?? { favorites: [], others: [] };
  } catch {
    return { favorites: [], others: [] };
  }
}

export function useShelf(index: Library, ready: boolean) {
  const [saved, set] = useState(initialOrder);
  const order = useMemo(() => reconcile(saved, index.books, index.trashedBooks), [index, saved]);
  const groups = useMemo(() => collections(index), [index]);
  const keys = useMemo(() => cards(order, index.books, groups), [index, order, groups]);
  const [focus, show] = useState('');
  const previous = useRef<string[]>([]);
  const current = resolveCard(keys, previous.current, focus);
  useEffect(() => {
    if (!ready) return;
    previous.current = keys;
    if (focus !== current) show(current);
  }, [ready, keys, current, focus]);

  // The native single-thread executor writes whole snapshots in gesture order.
  const confirmed = useRef(saved);
  const last = useRef(JSON.stringify(saved));
  const revision = useRef(0);
  function change(next: Order) {
    const raw = JSON.stringify(next);
    if (last.current === raw) return;
    const ticket = ++revision.current;
    last.current = raw;
    set(next);
    native.saveShelfOrder(raw).then(
      () => {
        confirmed.current = next;
      },
      () => {
        if (ticket !== revision.current) return;
        last.current = JSON.stringify(reconcile(confirmed.current, index.books, index.trashedBooks));
        set(confirmed.current);
        fail(new Error('Не удалось сохранить порядок тетрадей.'));
      },
    );
  }
  useEffect(() => {
    if (ready && JSON.stringify(saved) !== JSON.stringify(order)) change(order);
  }, [order, saved, ready]);
  return { order, change, keys, current, show, ...groups };
}
export type Shelf = ReturnType<typeof useShelf>;
