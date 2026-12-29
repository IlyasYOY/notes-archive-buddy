import { t } from './language';
import { useLayoutEffect, useState } from 'react';
import { WifiBadge, Wifi } from './Wifi';
import { Carousel } from './Carousel';
import type { Filter, Previews } from './shelf';
import type { Shelf } from './useShelf';
import { Alert, ScrollView, StyleSheet, Text, View, useWindowDimensions } from 'react-native';
import { Library as Index } from './archive';
import { IconButton } from './Icon';
import { Btn, Empty, Header, styles as s, Picture, ink, paper } from './ui';
import { Deck, SheetHandler, State } from './Deck';
export type Location = 'shelf' | 'recent' | 'book' | 'stack' | 'trash' | 'quick';

export type Collection = {
  origin: Location;
  index: Index;
  book: string;
  ids: string[];
  top: string;
  status: (k: string) => State;
  act: SheetHandler;
};
type Commands = {
  wifi: Wifi;
  covered: boolean;
  close: () => void;
  settings: () => void;
  create: () => void;
  review: () => void;
  bookOpen: (id: string) => void;
  edit: () => void;
  openCover: () => void;
  scan: () => void;
  filter: Filter;
  canFilter: boolean;
  changeFilter: (f: Filter) => void;
  purge: () => void;
  restoreBook: (id: string) => void;
  shelf: Shelf;
  previews: Previews;
  organize: () => void;
  anchor: React.RefObject<View | null>;
};
export function Landing(props: Collection & Commands) {
  const { origin, index, wifi, settings, review, shelf, previews, bookOpen, organize, create, scan } = props;
  const home = origin === 'shelf';
  const [opening, setOpening] = useState(false);
  useLayoutEffect(() => {
    if (!opening) return;
    // Back can interrupt a decode. Never reuse the previous visit's deadline.
    if (home) {
      setOpening(false);
      return;
    }
    // A missing or unreadable image must never block navigation.
    const fallback = setTimeout(() => setOpening(false), 900);
    return () => clearTimeout(fallback);
  }, [opening, home]);
  if (!home && origin !== 'stack' && origin !== 'recent') return <CollectionScreen {...props} />;

  // Keep the measured covers for Back. On entry, reveal the whole screen
  // together once the front scan (which may decode last) has its dimensions.
  return (
    <>
      <View
        style={{ flex: 1, opacity: home || opening ? 1 : 0 }}
        pointerEvents={home ? 'auto' : 'none'}
        importantForAccessibility={home ? 'auto' : 'no-hide-descendants'}
      >
        <Header title={t('Тетради')}>
          <WifiBadge wifi={wifi} inert={!home} />
          <IconButton name="settings" label={t('Настройки')} on={settings} inert={!home} />
        </Header>
        {index.conflicts.length > 0 && (
          <Btn label={t('Проверить изменения · ') + index.conflicts.length} on={review} inert={!home} />
        )}
        <Carousel
          index={index}
          shelf={shelf}
          active={home}
          previews={previews}
          open={(id) => {
            if (id === 'stack' || id === 'recent') setOpening(true);
            bookOpen(id);
          }}
          organize={organize}
          create={create}
        />
        <View style={{ alignItems: 'center', paddingTop: 6, paddingBottom: 16 }}>
          <IconButton
            name="camera"
            id="nav-scan"
            label={t('Скан')}
            floating
            primary
            on={scan}
            inert={!home}
          />
        </View>
      </View>
      {!home && (
        <View
          style={[StyleSheet.absoluteFill, { backgroundColor: paper, opacity: opening ? 0 : 1 }]}
          pointerEvents={opening ? 'none' : 'auto'}
          importantForAccessibility={opening ? 'no-hide-descendants' : 'auto'}
        >
          <CollectionScreen {...props} ready={opening ? () => setOpening(false) : undefined} />
        </View>
      )}
    </>
  );
}

function CollectionScreen({
  covered,
  origin,
  index,
  book,
  ids,
  top,
  status,
  act,
  close,
  edit,
  openCover,
  filter,
  canFilter,
  changeFilter,
  purge,
  restoreBook,
  anchor,
  ready,
}: Collection & Commands & { ready?: () => void }) {
  const { height } = useWindowDimensions();
  const opening = !!ready;
  const deck =
    ids.length > 0 ? (
      <Deck
        key={origin + book + filter}
        overview={origin === 'stack' || origin === 'book' || origin === 'recent'}
        covered={covered || opening}
        ready={ready}
        ids={ids}
        get={index.page}
        status={status}
        top={top}
        act={act}
        anchor={anchor}
      />
    ) : null;
  const volume = index.book(book);
  const trash = origin === 'trash',
    quick = origin === 'quick',
    inBook = origin === 'book';
  const title =
    origin === 'recent'
      ? t('Последние сканы')
      : trash
        ? t('Корзина')
        : quick
          ? t('Сканы')
          : inBook
            ? (volume?.name ?? t('Тетради'))
            : t('Стопка');
  const deletedBooks = trash && index.trashedBooks.length > 0;
  const toggle = (v: Filter) => changeFilter(filter === v ? null : v);
  const confirm = () =>
    Alert.alert(
      t('Очистить корзину?'),
      index.manualTrash
        ? t('Тетради, листы и тексты из корзины будут удалены навсегда на обоих устройствах.')
        : t('Все тетради, листы и тексты из корзины будут удалены навсегда.'),
      [
        { text: t('Отмена'), style: 'cancel' },
        { text: t('Удалить всё'), style: 'destructive', onPress: purge },
      ],
    );
  return (
    <>
      <Header title={title} back={close} inert={opening}>
        {trash && (ids.length > 0 || deletedBooks) && (
          <IconButton name="trash" id="trash-clear" danger label={t('Очистить корзину')} on={confirm} />
        )}
        {inBook && !!volume?.cover && <IconButton name="cover" label={t('Открыть обложку')} on={openCover} />}
        {inBook && <IconButton name="edit" label={t('Изменить тетрадь')} on={edit} />}
      </Header>
      {deletedBooks && (
        <ScrollView
          style={deck ? { maxHeight: Math.min(208, height * 0.29) } : { flex: 1 }}
          contentContainerStyle={{ paddingHorizontal: 18, gap: 10, paddingBottom: 12 }}
        >
          {index.trashedBooks.map((k) => {
            const b = index.book(k);
            return (
              <View key={k} testID={'trashed-' + k} style={[s.panel, s.between, { padding: 10 }]}>
                <View
                  style={{
                    width: 44,
                    height: 58,
                    borderRadius: 5,
                    backgroundColor: b.color,
                    overflow: 'hidden',
                    alignItems: 'center',
                    justifyContent: 'center',
                  }}
                >
                  {b.cover ? (
                    <Picture name={index.page(b.cover).image} turns={index.page(b.cover).turns} />
                  ) : (
                    <View style={{ width: 26, height: 12, backgroundColor: '#f4edd6' }} />
                  )}
                </View>
                <Text numberOfLines={2} style={{ flex: 1, color: ink, fontSize: 17, fontWeight: '600' }}>
                  {b.name}
                </Text>
                <IconButton
                  name="restore"
                  id={'restore-' + k}
                  label={t('Восстановить тетрадь ') + b.name}
                  on={() => restoreBook(k)}
                />
              </View>
            );
          })}
        </ScrollView>
      )}
      {!trash && !quick && ids.length > 0 && (
        <View
          style={{
            flexDirection: 'row',
            height: 48,
            paddingHorizontal: 18,
            gap: 4,
          }}
        >
          {canFilter && (
            <>
              <IconButton
                name="pending"
                id="filter-pending"
                inert={opening}
                label={t('Нераспознанное')}
                active={filter === 'pending'}
                on={() => toggle('pending')}
              />
              <IconButton
                name="done"
                id="filter-done"
                inert={opening}
                label={t('Распознано')}
                active={filter === 'done'}
                on={() => toggle('done')}
              />
            </>
          )}
        </View>
      )}
      {deck ??
        (deletedBooks ? null : (
          <ScrollView contentContainerStyle={{ flexGrow: 1, justifyContent: 'center' }}>
            <Empty
              title={
                trash
                  ? t('Корзина пуста')
                  : quick
                    ? t('Нет нераспознанных листов')
                    : inBook
                      ? t('Пока нет листов')
                      : t('Стопка разобрана')
              }
              text=""
            />
          </ScrollView>
        ))}
    </>
  );
}
