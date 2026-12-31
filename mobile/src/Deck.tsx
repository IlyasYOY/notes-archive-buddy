import { t } from './language';
import React, { useEffect, useRef, useState } from 'react';
import {
  AccessibilityInfo,
  Animated,
  Easing,
  FlatList,
  NativeSyntheticEvent,
  Pressable,
  requireNativeComponent,
  StyleSheet,
  Text,
  View,
  ViewProps,
} from 'react-native';
import { type Bounds, sheetInsets, windowIds } from './turn';
import { automaticNumber, numberOf, Page } from './archive';
import { Icon, IconButton, paths } from './Icon';
import { Picture, green, ink, paper, native, muted } from './ui';
import { thumbnailCell, thumbnailGrid, ThumbnailRatios } from './thumbnail';

export type State = 'blank' | 'waiting' | 'sending' | 'done' | 'partial' | 'error';
export type Action =
  | 'overview'
  | 'spread'
  | 'commitSpread'
  | 'cancelSpread'
  | 'select'
  | 'issue'
  | 'open'
  | 'send'
  | 'trash'
  | 'text'
  | 'next'
  | 'prev'
  | 'toggle'
  | 'assign';
export const statusName = {
  blank: 'Без текста',
  waiting: 'В очереди',
  sending: 'Распознаётся',
  done: 'Распознано',
  partial: 'Неполный ответ',
  error: 'Ошибка распознавания',
} as const satisfies Record<State, string>;
export const labelFor = (page: Page, state: State) =>
  [t('Лист'), numberOf(page)].filter(Boolean).join(' ') +
  ', ' +
  t(statusName[state]) +
  (automaticNumber(page)
    ? t(', номер определён автоматически')
    : numberOf(page)
      ? t(', номер указан вручную')
      : '');
type Detail = { identity: string; action: Action; target?: string };
const Surface = requireNativeComponent<
  ViewProps & {
    faces: string[];
    loadedMask: number;
    room: number;
    directions: number;
    hints: Partial<Record<Action, string>>;
    ratio: number;
    onSheet: (e: NativeSyntheticEvent<Detail>) => void;
  }
>('BuddySheet');
type TableProps = ViewProps & {
  phase: 'deck' | 'tracking' | 'open' | 'closing';
  onFolded: () => void;
};
const TableSurface = requireNativeComponent<TableProps & { reduced: boolean }>('BuddyTable');
export function SheetTable(props: TableProps) {
  const [reduced, reduce] = useState(true);
  useEffect(() => {
    void AccessibilityInfo.isReduceMotionEnabled().then(reduce);
    const sub = AccessibilityInfo.addEventListener('reduceMotionChanged', reduce);
    return () => sub.remove();
  }, []);
  return <TableSurface {...props} reduced={reduced} />;
}
const NEXT = 1,
  PREV = 2,
  TRASH = 4,
  SEND = 8,
  TEXT = 16,
  SELECT = 32,
  ZOOM = 64,
  TOGGLE = 128,
  ASSIGN = 256,
  OVERVIEW = 512;
type Item = { id: string; page: Page; state: State };
export type Source = { ids: string[]; get: (id: string) => Page; status: (id: string) => State };
export type SheetHandler = (id: string, image: string, action: Action) => void;
const faceKey = (id: string, page: Page) => id + ':' + page.image + ':' + (page.turns ?? 0);
const s = StyleSheet.create({
  face: {
    ...StyleSheet.absoluteFillObject,
    backgroundColor: '#fffef9',
    overflow: 'hidden',
    borderRadius: 9,
    borderColor: '#182e2312',
    borderWidth: 1,
  },
  shadow: { backgroundColor: '#fffef9', borderRadius: 9, elevation: 4 },
  dot: {
    backgroundColor: '#fcfdf8',
    padding: 6,
    borderRadius: 17,
    position: 'absolute',
    right: 8,
    top: 8,
    elevation: 3,
  },
  check: {
    backgroundColor: green,
    borderRadius: 16,
    width: 28,
    height: 28,
    alignItems: 'center',
    justifyContent: 'center',
    position: 'absolute',
    left: 9,
    top: 9,
  },
  number: {
    fontWeight: '600',
    fontSize: 13,
    color: ink,
    position: 'absolute',
    right: 9,
    bottom: 9,
    borderRadius: 8,
    paddingHorizontal: 8,
    paddingVertical: 3,
    backgroundColor: '#fffef9ed',
  },
});
function Progress() {
  const spin = useRef(new Animated.Value(0)).current;
  useEffect(() => {
    const timer = Animated.loop(
      Animated.timing(spin, { toValue: 1, duration: 1100, easing: Easing.linear, useNativeDriver: true }),
    );
    timer.start();
    return () => timer.stop();
  }, [spin]);
  return (
    <Animated.View
      style={{
        transform: [{ rotate: spin.interpolate({ inputRange: [0, 1], outputRange: ['0deg', '360deg'] }) }],
      }}
    >
      <Icon name="sending" size={20} />
    </Animated.View>
  );
}
export function Badge({ state }: { state: State }) {
  if (state === 'blank') return null;
  return (
    <View
      pointerEvents="none"
      style={[
        s.dot,
        state === 'partial' && { backgroundColor: '#fff1c9' },
        state === 'error' && { backgroundColor: '#ffebe5' },
      ]}
    >
      {state === 'sending' ? (
        <Progress />
      ) : (
        <Icon
          name={state}
          size={20}
          color={state === 'partial' ? '#885303' : state === 'error' ? '#a52222' : green}
        />
      )}
    </View>
  );
}
// Keep the hit target outside the native gesture surface and the checkbox.
// The visible badge still travels with the card, and other marks pass touches through.
type Insets = ReturnType<typeof sheetInsets>;
function IssueTarget({ id, state, on, inset }: { id: string; state: State; on: () => void; inset?: Insets }) {
  if (state !== 'partial' && state !== 'error') return null;
  return (
    <Pressable
      testID={'issue-' + id}
      accessibilityRole="button"
      accessibilityLabel={t(statusName[state]) + t('. Показать причину')}
      style={({ pressed }) => ({
        position: 'absolute',
        right: inset?.right ?? 0,
        top: inset?.top ?? 0,
        width: 48,
        height: 48,
        zIndex: 2,
        borderRadius: 24,
        backgroundColor: pressed ? '#1c332b18' : 'transparent',
      })}
      onPress={on}
    />
  );
}
function Details({
  page,
  state,
  cover,
  numberTestID,
}: {
  page: Page;
  state: State;
  cover: boolean;
  numberTestID?: string;
}) {
  const n = numberOf(page);
  return (
    <View pointerEvents="none" style={StyleSheet.absoluteFill}>
      {!cover && !!n && (
        <Text
          testID={numberTestID}
          accessible={false}
          importantForAccessibility="no"
          style={[s.number, automaticNumber(page) && { color: '#666666' }]}
        >
          {n}
        </Text>
      )}
      <Badge state={state} />
    </View>
  );
}
// Keep full-screen controls in window coordinates while the photo expands.
// The hit target must stay under the finger for the entire press.
export function ViewerDetails({
  id,
  page,
  state,
  cover,
  explain,
}: Item & { cover: boolean; explain: () => void }) {
  return (
    <>
      <Details page={page} state={state} cover={cover} numberTestID="viewer-number-badge" />
      <IssueTarget id={id} state={state} on={explain} />
    </>
  );
}
// Keep the processed scan mounted beneath the original until the new file is
// decoded. Only the active viewer ever retains both resolutions.
function ViewerImage({ scan, shown, loaded }: { scan: Page; shown: Page; loaded?: (r: number) => void }) {
  const [original, keep] = useState('');
  const [imageRatio, photo] = useState(0);
  const [scanRatio, page] = useState(0);
  const opacity = useRef(new Animated.Value(0)).current;
  const alternate = scan.image !== shown.image;
  useEffect(() => {
    if (alternate) keep(shown.image);
  }, [alternate, shown.image]);
  const visible = alternate && shown.image === original && imageRatio > 0;
  const ratio = visible ? imageRatio : scanRatio;
  const notify = useRef(loaded);
  notify.current = loaded;
  useEffect(() => {
    if (ratio) notify.current?.(ratio);
  }, [ratio, shown.image, shown.turns]);
  useEffect(() => {
    const a = Animated.timing(opacity, { toValue: visible ? 1 : 0, duration: 155, useNativeDriver: true });
    a.start();
    return () => a.stop();
  }, [visible, opacity]);
  return (
    <>
      <Picture name={scan.image} turns={scan.turns} full loaded={page} />
      {!!original && (
        <Animated.View style={[StyleSheet.absoluteFill, { opacity, backgroundColor: paper }]}>
          <Picture key={original} name={original} full loaded={photo} />
        </Animated.View>
      )}
    </>
  );
}
function Card({
  page,
  state,
  chosen = false,
  cover = false,
  full = false,
  scan,
  inset,
  loaded,
}: {
  page: Page;
  state: State;
  chosen?: boolean;
  cover?: boolean;
  full?: boolean;
  scan?: Page;
  inset?: Insets;
  loaded?: (n: number) => void;
}) {
  return (
    <View
      collapsable={false}
      pointerEvents="none"
      style={[
        s.face,
        inset && { ...inset, bottom: inset.top, left: inset.right },
        (full || inset) && { borderWidth: 0, backgroundColor: 'transparent' },
        full && { borderRadius: 0 },
      ]}
    >
      {scan ? (
        <ViewerImage scan={scan} shown={page} loaded={loaded} />
      ) : (
        <Picture name={page.image} turns={page.turns} loaded={loaded} />
      )}
      {chosen && (
        <>
          <View style={[StyleSheet.absoluteFill, { borderWidth: 3, borderColor: green, borderRadius: 9 }]} />
          <View style={s.check}>
            <Icon name="check" color="white" size={18} />
          </View>
        </>
      )}
      {!full && <Details page={page} state={state} cover={cover} />}
    </View>
  );
}
export function Sheet({
  id,
  page,
  state,
  act,
  ids,
  get,
  status,
  full = false,
  overview = false,
  room = 1,
  bounds,
  locked = false,
  covered = false,
  cover = false,
  ready,
}: Item &
  Source & {
    act: SheetHandler;
    full?: boolean;
    locked?: boolean;
    covered?: boolean;
    overview?: boolean;
    room?: number;
    bounds?: Bounds;
    cover?: boolean;
    ready?: (r: number) => void;
  }) {
  const layers = windowIds(ids, id, full).map((k) => {
    const item = k === id ? page : get(k);
    return { id: k, page: item, key: faceKey(k, item) };
  });
  const faces = layers.map((item) => item.key);
  const [sizes, setSizes] = useState<Record<string, number>>({});
  const loaded = (key: string, ratio: number) =>
    setSizes((old) => {
      if (old[key] === ratio) return old;
      const entries = Object.entries(old).filter(([k]) => faces.includes(k));
      return { ...Object.fromEntries(entries), [key]: ratio };
    });
  const insets = bounds && faces.map((key) => sheetInsets(bounds, sizes[key]));
  const mask = faces.reduce((bits, key, i) => (sizes[key] ? bits | (1 << i) : bits), 0);
  const canTurn = layers.length > 1;

  const actions = locked || page.trash ? 0 : TRASH | (state === 'blank' ? SEND : page.answer ? TEXT : 0);
  const flags =
    actions |
    (overview && !covered ? OVERVIEW : 0) |
    (canTurn ? PREV | NEXT : 0) |
    (full ? ZOOM | TOGGLE | (locked || page.trash ? 0 : ASSIGN) : SELECT);
  const identity = faces[0];
  const names: Partial<Record<Action, string>> = full ? {} : { open: t('Открыть лист') };
  const hints: Partial<Record<Action, string>> = {};
  function swipe(action: Action, label: string, icon: string) {
    names[action] = label;
    if (!covered) hints[action] = icon;
  }
  if (flags & OVERVIEW) names.overview = t('Обзор листов');
  if (!full) names.select = t('Выбрать лист');
  if (canTurn) {
    // The page turn itself shows navigation. Keep both accessibility actions.
    names.prev = t('Предыдущий лист');
    names.next = t('Следующий лист');
  }
  if (flags & TOGGLE)
    swipe(
      'toggle',
      t('Переключить скан и оригинал'),
      page.image === get(id).image ? paths.original : paths.blank,
    );
  if (flags & ASSIGN)
    swipe(
      'assign',
      page.book ? t('Изменить номер') : t('Перенести в тетрадь'),
      page.book ? paths.number : paths.move,
    );
  if (actions & TRASH) swipe('trash', t('В корзину'), paths.trash);
  if (actions & SEND) swipe('send', t('Распознать'), paths.send);
  if (actions & TEXT) swipe('text', t('Открыть текст'), paths.text);
  return (
    <>
      <Surface
        testID={full ? 'viewer-image' : 'deck-top'}
        style={StyleSheet.absoluteFill}
        focusable={!covered}
        accessible
        accessibilityLabel={labelFor(page, state)}
        accessibilityRole={full ? 'image' : 'button'}
        accessibilityActions={Object.entries(names).map(([name, label]) => ({ name, label }))}
        onAccessibilityAction={(e) => {
          const action = e.nativeEvent.actionName as Action;
          if (names[action]) act(id, page.image, action);
        }}
        ratio={sizes[identity] ?? 0}
        faces={faces}
        loadedMask={mask}
        room={room}
        directions={flags}
        hints={hints}
        onSheet={(e) => {
          const r = e.nativeEvent;
          if (
            r.action === 'cancelSpread' ||
            r.action === 'commitSpread' ||
            (r.action === 'spread' && r.identity === identity && names.overview)
          ) {
            act(id, page.image, r.action);
            return;
          }
          if (r.action === 'next' && r.target !== faces[1]) return;
          if (r.action === 'prev' && r.target !== faces.at(-1)) return;
          if (r.identity === identity && names[r.action]) act(id, page.image, r.action);
        }}
      >
        {layers.map((item, i) => (
          <Card
            key={full ? item.id : item.key}
            inset={insets?.[i]}
            scan={full ? get(item.id) : undefined}
            page={item.page}
            state={item.id === id ? state : status(item.id)}
            full={full}
            cover={cover}
            loaded={(ratio) => {
              loaded(item.key, ratio);
              if (item.id === id) ready?.(ratio);
            }}
          />
        ))}
      </Surface>
      {!full && !covered && (
        <IssueTarget id={id} inset={insets?.[0]} state={state} on={() => act(id, page.image, 'issue')} />
      )}
    </>
  );
}
export function Deck({
  overview,
  covered,
  ready,
  ids,
  get,
  status,
  top,
  act,
  anchor,
}: Source & {
  covered: boolean;
  overview: boolean;
  ready?: () => void;
  top: string;
  act: SheetHandler;
  anchor: React.RefObject<View | null>;
}) {
  const [extent, resize] = useState({ width: 0, height: 0 });
  const i = Math.max(ids.indexOf(top), 0);
  const front = ids[i];
  const w = Math.max(0, Math.min(extent.width - 44, (extent.height - 42) * 0.735));
  const h = w / 0.735;
  if (!front) return null;
  return (
    <View
      testID="deck"
      style={{ flex: 1, overflow: 'hidden', alignItems: 'center', justifyContent: 'center' }}
      onLayout={(e) => {
        const { width, height } = e.nativeEvent.layout;
        resize({ width, height });
      }}
    >
      {w > 0 && (
        <View
          ref={anchor}
          collapsable={false}
          style={{ width: w, height: h, marginTop: ids.length > 1 ? 13 : 0 }}
        >
          <Sheet
            overview={overview}
            covered={covered}
            ready={ready}
            id={front}
            room={extent.height / h}
            bounds={{ width: w, height: h }}
            page={get(front)}
            state={status(front)}
            ids={ids}
            get={get}
            status={status}
            act={act}
          />
        </View>
      )}
    </View>
  );
}
function useThumbnailRatio(name: string, headerRatios: ThumbnailRatios) {
  const [result, set] = useState<{ name: string; ratio: number } | null>(null);
  useEffect(() => {
    let live = true;
    void headerRatios.request(name).then((ratio) => {
      if (live) set({ name, ratio });
    });
    return () => {
      live = false;
    };
  }, [name, headerRatios]);
  return result?.name === name ? result.ratio : headerRatios.peek(name);
}
// The native transition matches the decoded scan, including rotation, to a
// deck face. The exact photo box is transparent, with no baked-in white card.
// Metadata is known before Picture mounts, so image decode cannot reflow it.
function Thumbnail({
  page,
  state,
  id,
  chosen,
  ratio,
  marks,
}: Item & { chosen: boolean; ratio?: number; marks: boolean }) {
  const [ready, decoded] = useState(false);
  const key = faceKey(id, page);
  return (
    <View collapsable={false} nativeID={(ready && ratio ? 'face:' : 'loading:') + key} style={{ flex: 1 }}>
      {ratio ? (
        <Picture name={page.image} turns={page.turns} loaded={() => decoded(true)} />
      ) : (
        <View style={{ flex: 1, alignItems: 'center', justifyContent: 'center' }}>
          <Icon name="original" color={muted} />
        </View>
      )}
      {chosen && (
        <View
          pointerEvents="none"
          style={[StyleSheet.absoluteFill, { borderWidth: 3, borderColor: green }]}
        />
      )}
      {marks && chosen && (
        <View pointerEvents="none" style={s.check}>
          <Icon name="check" color="white" size={18} />
        </View>
      )}
      {marks && <Details page={page} state={state} cover={false} />}
    </View>
  );
}
function ChoiceCell({
  item,
  headerRatios,
  size,
  row,
  browsing,
  page,
  state,
  chosen,
  choose,
  toggle,
  explain,
}: {
  item: string;
  headerRatios: ThumbnailRatios;
  size: number;
  row: number;
  browsing: boolean;
  page: Page;
  state: State;
  chosen: boolean;
  choose: (id: string) => void;
  toggle: (id: string) => void;
  explain: (id: string) => void;
}) {
  const ratio = useThumbnailRatio(page.image, headerRatios);
  const slot = { width: size - 12, height: row - 12 };
  const { image, externalMarks, issue } = thumbnailCell(slot, ratio ?? 0, page.turns ?? 0);
  return (
    <View style={{ width: size, height: row, padding: 6 }}>
      <View style={{ flex: 1 }}>
        <Pressable
          testID={'choice-' + item}
          accessibilityLabel={labelFor(page, state)}
          accessibilityRole={browsing ? 'button' : 'checkbox'}
          accessibilityState={browsing ? undefined : { checked: chosen }}
          onLongPress={() => (browsing ? choose(item) : toggle(item))}
          onPress={() => toggle(item)}
          style={{ flex: 1, alignItems: 'center', justifyContent: 'center' }}
        >
          <View style={image}>
            <Thumbnail
              key={faceKey(item, page)}
              id={item}
              page={page}
              state={state}
              chosen={chosen}
              ratio={ratio}
              marks={!externalMarks}
            />
          </View>
          {externalMarks && <Details page={page} state={state} cover={false} />}
          {externalMarks && chosen && (
            <View pointerEvents="none" style={s.check}>
              <Icon name="check" color="white" size={18} />
            </View>
          )}
        </Pressable>
        {!browsing && <IssueTarget id={item} state={state} on={() => explain(item)} inset={issue} />}
      </View>
    </View>
  );
}

type GridProps = Source & {
  browsing: boolean;
  choose: (id: string) => void;
  initial: string;
  selected: string[];
  explain: (id: string) => void;
  toggle: (id: string) => void;
  close: () => void;
  all: () => void;
  children?: React.ReactNode;
};
export function ChoiceGrid(props: GridProps) {
  const [size, resize] = useState<Bounds>({ width: 0, height: 0 });
  // Reopen with fresh headers because a restore can replace same-name media.
  // The reader survives scroll, resize and overview ↔ selection in this table.
  const [headerRatios] = useState(
    () => new ThumbnailRatios((names) => native.imageRatios(JSON.stringify(names))),
  );
  return (
    <View style={{ flex: 1 }} onLayout={({ nativeEvent: { layout } }) => resize(layout)}>
      {thumbnailGrid(size) && <PageRows {...props} {...size} headerRatios={headerRatios} />}
    </View>
  );
}

function PageRows({
  headerRatios,
  width,
  height,
  browsing,
  choose,
  ids,
  get,
  status,
  initial,
  selected,
  explain,
  toggle,
  close,
  all,
  children,
}: GridProps & Bounds & { headerRatios: ThumbnailRatios }) {
  const { cols, size, row } = thumbnailGrid({ width, height })!;
  // Keep the first visible row anchored by page across a width change.
  // Switching from overview to selection keeps the same list instance.
  const visible = useRef(initial);
  const index = Math.max(0, Math.floor(ids.indexOf(visible.current) / cols));
  const set = new Set(selected);
  return (
    <>
      <View
        nativeID="table-header"
        style={{
          flexDirection: 'row',
          height: 48,
          paddingHorizontal: 12,
          alignItems: 'center',
          justifyContent: 'space-between',
        }}
      >
        <IconButton
          id={browsing ? 'overview-close' : 'selection-close'}
          name={browsing ? 'back' : 'close'}
          label={browsing ? t('Вернуться к листу') : t('Закрыть выделение')}
          on={close}
        />
        {browsing ? (
          <Text numberOfLines={1} style={{ flex: 1, fontSize: 19, fontWeight: '600', color: ink }}>
            {t('Обзор листов')}
          </Text>
        ) : (
          <IconButton
            id="selection-all"
            name="select"
            active={!!ids.length && selected.length === ids.length}
            label={selected.length === ids.length ? t('Снять выделение со всех') : t('Выбрать все')}
            on={all}
          />
        )}
      </View>
      <FlatList
        key={cols + '/' + width}
        onScroll={({ nativeEvent: { contentOffset } }) => {
          const id = ids[Math.max(0, Math.round(contentOffset.y / row)) * cols];
          if (id) visible.current = id;
        }}
        scrollEventThrottle={80}
        testID={browsing ? 'overview-grid' : 'selection-grid'}
        numColumns={cols}
        data={ids}
        extraData={selected}
        keyExtractor={(id) => id}
        initialScrollIndex={index}
        getItemLayout={(_, i) => ({ length: row, offset: row * i, index: i })}
        style={{ flex: 1 }}
        contentContainerStyle={{ paddingHorizontal: 16, paddingBottom: 12 }}
        initialNumToRender={5}
        windowSize={5}
        renderItem={({ item }) => (
          <ChoiceCell
            headerRatios={headerRatios}
            item={item}
            size={size}
            row={row}
            browsing={browsing}
            page={get(item)}
            state={status(item)}
            chosen={set.has(item)}
            choose={choose}
            toggle={toggle}
            explain={explain}
          />
        )}
      />
      <View
        nativeID="table-footer"
        style={{
          paddingHorizontal: 16,
          paddingVertical: 6,
          flexDirection: 'row',
          justifyContent: 'space-between',
          alignItems: 'center',
          height: 60,
          backgroundColor: browsing ? paper : '#eef1e8',
        }}
      >
        {browsing ? null : children}
      </View>
    </>
  );
}
