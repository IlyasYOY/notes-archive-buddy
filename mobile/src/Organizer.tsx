import { t } from './language';
import { useEffect, useRef, useState } from 'react';
import { GestureResponderEvent, ScrollView, Text, View, useWindowDimensions } from 'react-native';
import type { Library } from './archive';
import { Cover } from './Carousel';
import { IconButton } from './Icon';
import { reorder, toggle } from './shelf';
import type { Shelf } from './useShelf';
import { Header, green, ink, wash } from './ui';

type Slot = { id: string; x: number; y: number; favorite: boolean };
type Drag = { start: Slot; offset: number; dx: number; dy: number };
export function Organizer({ index, shelf, back }: { index: Library; shelf: Shelf; back: () => void }) {
  const { width } = useWindowDimensions();
  return (
    <>
      <Header title={t('Тетради')} back={back} />
      <Grid key={width + index.books.join(',')} index={index} shelf={shelf} width={width} />
    </>
  );
}
function Grid({ index, shelf, width }: { index: Library; shelf: Shelf; width: number }) {
  const cols = Math.max(2, Math.floor((width - 16) / 114));
  const cell = (width - 16) / cols;
  const w = Math.min(116, cell - 30),
    row = Math.ceil(w * 1.38 + 64);
  const slots: Slot[] = [];
  const labels: { y: number; title: string }[] = [];
  const visible = new Set(index.books);
  let height = 0;
  for (const favorite of [true, false]) {
    const ids = (favorite ? shelf.order.favorites : shelf.order.others).filter((k) => visible.has(k));
    if (!ids.length) continue;
    labels.push({
      y: height,
      title: favorite
        ? t('Избранные')
        : shelf.order.favorites.some((k) => visible.has(k))
          ? t('Остальные')
          : t('Все тетради'),
    });
    height += 44;
    ids.forEach((id, i) =>
      slots.push({ id, x: 8 + (i % cols) * cell, y: height + Math.floor(i / cols) * row, favorite }),
    );
    height += Math.ceil(ids.length / cols) * row;
  }
  const scroll = useRef<ScrollView>(null),
    offset = useRef(0),
    viewport = useRef(0);
  const active = useRef<Drag | null>(null);
  const [moving, set] = useState<Drag | null>(null);
  const timer = useRef<ReturnType<typeof setInterval> | undefined>(undefined);
  useEffect(() => () => clearInterval(timer.current), []);
  function hit(d: Drag) {
    const x = d.start.x + d.dx,
      y = d.start.y + d.dy + offset.current - d.offset;
    return slots.find(
      (s) => s.favorite === d.start.favorite && Math.abs(s.x - x) < cell / 2 && Math.abs(s.y - y) < row / 2,
    );
  }
  function finish(save: boolean) {
    clearInterval(timer.current);
    const d = active.current;
    active.current = null;
    set(null);
    if (!d || !save) return;
    const to = hit(d);
    if (to) shelf.change(reorder(shelf.order, index.books, d.start.id, to.id));
  }
  const origin = useRef({ x: 0, y: 0 });
  function move(e: GestureResponderEvent) {
    if (!active.current) return;
    const { pageX, pageY } = e.nativeEvent;
    active.current = { ...active.current, dx: pageX - origin.current.x, dy: pageY - origin.current.y };
    set(active.current);
  }
  function pan(start: Slot) {
    return {
      onStartShouldSetResponder: () => !active.current,
      onResponderTerminationRequest: () => false,
      onResponderGrant: (e: GestureResponderEvent) => {
        origin.current = { x: e.nativeEvent.pageX, y: e.nativeEvent.pageY };
        active.current = { start, offset: offset.current, dx: 0, dy: 0 };
        set(active.current);
        timer.current = setInterval(() => {
          const d = active.current;
          if (!d || Math.abs(d.dy) < 10) return;
          const y = start.y + row / 2 + d.dy - d.offset;
          const step = y < 56 ? -10 : y > viewport.current - 56 ? 10 : 0;
          if (!step) return;
          const next = Math.max(0, Math.min(height - viewport.current, offset.current + step));
          if (next === offset.current) return;
          offset.current = next;
          scroll.current?.scrollTo({ y: next, animated: false });
          set({ ...d });
        }, 24);
      },
      onResponderMove: move,
      onResponderRelease: (e: GestureResponderEvent) => {
        move(e);
        finish(true);
      },
      onResponderTerminate: () => finish(false),
    };
  }
  const over = moving && hit(moving);
  return (
    <ScrollView
      ref={scroll}
      testID="organizer"
      scrollEnabled={!moving}
      scrollEventThrottle={16}
      onLayout={(e) => (viewport.current = e.nativeEvent.layout.height)}
      onScroll={(e) => (offset.current = e.nativeEvent.contentOffset.y)}
    >
      <View style={{ height }}>
        {labels.map((l) => (
          <Text
            key={l.title}
            style={{
              position: 'absolute',
              top: l.y + 9,
              left: 20,
              color: green,
              fontSize: 16,
              fontWeight: '600',
            }}
          >
            {l.title}
          </Text>
        ))}
        {slots.map((slot) => {
          const { id, x, y, favorite } = slot;
          const name = index.book(id).name;
          const drag = moving?.start.id === id ? moving : null;
          return (
            <View
              key={id}
              style={{
                position: 'absolute',
                left: x,
                top: y,
                width: cell,
                height: row - 5,
                borderRadius: 14,
                alignItems: 'center',
                backgroundColor: over?.id === id ? wash : 'transparent',
              }}
            >
              <View
                testID={'drag-' + id}
                {...pan(slot)}
                accessible
                accessibilityLabel={t('Переместить ') + name}
                accessibilityRole="adjustable"
                accessibilityActions={[
                  { name: 'increment', label: t('Вперёд') },
                  { name: 'decrement', label: t('Назад') },
                ]}
                onAccessibilityAction={(e) => {
                  const group = slots.filter((v) => v.favorite === favorite);
                  const i =
                    group.findIndex((k) => k.id === id) + (e.nativeEvent.actionName === 'increment' ? 1 : -1);
                  if (group[i]) shelf.change(reorder(shelf.order, index.books, id, group[i].id));
                }}
                style={{ paddingTop: 5, opacity: drag ? 0.2 : 1 }}
              >
                <View pointerEvents="none">
                  <Cover index={index} id={id} width={w} />
                </View>
              </View>
              <View style={{ flexDirection: 'row', alignItems: 'center', width: w + 12 }}>
                <Text style={{ flex: 1, color: ink, fontSize: 14 }} numberOfLines={1}>
                  {name}
                </Text>
                <IconButton
                  name="star"
                  id={'favorite-' + id}
                  label={(favorite ? t('Убрать из избранного ') : t('В избранное ')) + name}
                  active={favorite}
                  on={() => shelf.change(toggle(shelf.order, id))}
                />
              </View>
            </View>
          );
        })}
        {moving && (
          <View
            pointerEvents="none"
            style={{
              position: 'absolute',
              left: moving.start.x + moving.dx + (cell - w) / 2,
              top: moving.start.y + moving.dy + offset.current - moving.offset + 5,
              transform: [{ scale: 1.06 }, { rotate: '-3deg' }],
            }}
          >
            <Cover index={index} id={moving.start.id} width={w} />
          </View>
        )}
      </View>
    </ScrollView>
  );
}
