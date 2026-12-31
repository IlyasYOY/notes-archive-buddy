import { t, Language, Preference, setLanguage } from './language';
import { useEffect, useRef, useState } from 'react';
import { ActivityIndicator, AppState, DeviceEventEmitter, BackHandler, Modal, Text, View, ToastAndroid, Platform } from 'react-native';
import {
  addFrame,
  Archive,
  history,
  moveSheets,
  patch,
  uid,
  view,
  saveBook,
  setBookTrash,
  rotateScan,
} from './archive';
import { neighbor } from './turn';
import type { Exit } from './useExpand';
import { canRequest } from './session';
import { fail, useArchive } from './useArchive';
import { Btn, Body, Header, Picture, styles as s, green, native, paper } from './ui';
import { BookForm, Preferences } from './Forms';
import { ChoiceGrid, SheetHandler, SheetTable } from './Deck';
import { Editor, Draft } from './Editor';
import { Landing, Location } from './Library';
import { IssuePanel } from './IssuePanel';
import { Viewer, Mode, History } from './Viewer';
import { IconButton } from './Icon';
import { collectionView, current, Filter, FilterVisit, Position, RECENT, STACK } from './shelf';
import { useShelf } from './useShelf';
import { Organizer } from './Organizer';
import { Scan } from './Scan';
import { useWifi, WifiPanel } from './Wifi';

type Screen =
  | Location
  | 'organize'
  | 'settings'
  | 'create'
  | 'edit'
  | 'review'
  | 'history'
  | 'page'
  | 'scan'
  | 'photoPicker';
const locations: Location[] = ['shelf', 'recent', 'stack', 'book', 'trash', 'quick'];
const toast = (message: string) => ToastAndroid.show(message, ToastAndroid.SHORT);

type Interface = { preference: Preference; language: Language };
setLanguage(native.language);

export default function App() {
  const [interfaceState, refreshLanguage] = useState<Interface>({ preference: native.preference, language: native.language });
  function applyLanguage(value: Interface) {
    setLanguage(value.language);
    refreshLanguage(value);
  }
  useEffect(() => {
    // React can keep the bridge alive across activity recreation.
    const read = () => native.currentLanguage().then(applyLanguage).catch(fail);
    const locale = DeviceEventEmitter.addListener('buddyLocale', read);
    const state = AppState.addEventListener('change', (s) => {
      if (s === 'active') read();
    });
    read();
    return () => {
      locale.remove();
      state.remove();
    };
  }, []);
  async function chooseLanguage(next: Preference) {
    try {
      const language = await native.setLanguage(next);
      applyLanguage({ preference: next, language });
    } catch {
      fail(new Error(t('Не удалось сохранить язык.')));
    }
  }
  const {
    state: a,
    ready,
    open: reload,
    problem,
    key,
    setKey,
    doc,
    queue,
    session,
    status,
    problemFor,
    recognize,
  } = useArchive();
  const [routes, route] = useState<Screen[]>(['shelf']);
  const screen = routes[routes.length - 1];
  useEffect(() => {
    native.screen(screen);
  }, [screen]);
  const [bookId, book] = useState('');
  const [filters, setFilters] = useState<Record<string, Filter>>({});
  const [visit, setVisit] = useState<FilterVisit>();
  const [positions, position] = useState<Record<string, Position>>({});
  const shelf = useShelf(a, ready);
  const [table, setTable] = useState<{
    mode: 'tracking' | 'overview' | 'selection';
    closing?: boolean;
    chosen: string[];
    ids: string[];
    top: string;
  } | null>(null);
  const selection = table?.mode === 'selection' ? table : null;
  const [moving, move] = useState(false);
  const [id, setId] = useState('');
  const [mode, setMode] = useState<Mode>('scan');
  const anchor = useRef<View>(null);
  const animateOpen = useRef(false);
  const [closing, closePage] = useState<Exit | null>(null);
  const [draft, setDraft] = useState<Draft | null>(null);
  const [explaining, explain] = useState('');
  const issue = explaining ? problemFor(explaining) : undefined;
  useEffect(() => {
    if (explaining && !issue) explain('');
  }, [explaining, issue]);
  const [busy, setBusy] = useState(false);
  const wifi = useWifi(session, doc, ready, busy || screen === 'edit' || screen === 'review');
  const preparing = useRef(false);
  const captured = useRef(new Set<string>());
  const origin = routes.filter((r) => locations.includes(r as Location)).at(-1) as Location;
  const target = origin === 'book' ? bookId : '';
  const scope = origin + target;
  const { stack, recent } = shelf;
  // Only the unfiltered collection can end a visit to the stack.
  const stackFinished = origin === STACK && !stack.length;
  const pending = routes.includes('scan') ? stack.filter((k) => status(k) !== 'done') : [];
  const done = (k: string) => status(k) === 'done';
  const onShelf = origin === 'shelf' || stackFinished;
  function list(key: string, all: string[]) {
    return collectionView(key, all, filters[key] ?? null, positions, done, onShelf ? undefined : visit);
  }
  // Both covers stay mounted behind an open collection.
  const withShelf = onShelf || origin === STACK || origin === RECENT;
  const looseView = list(STACK, withShelf ? stack : []);
  const recentView = list(RECENT, withShelf ? recent : []);
  const {
    ids,
    filter,
    location,
    top,
    canFilter,
    visit: activeVisit,
  } = origin === STACK
    ? looseView
    : origin === RECENT
      ? recentView
      : list(
          scope,
          origin === 'shelf'
            ? []
            : origin === 'quick'
              ? pending
              : origin === 'trash'
                ? a.ids
                    .filter((k) => a.page(k).trash && !a.bundled.has(k))
                    .sort((x, y) => a.page(y).trashedAt - a.page(x).trashedAt)
                : a.group(target),
        );
  const nextVisit = onShelf ? undefined : activeVisit;
  useEffect(() => setVisit(nextVisit), [nextVisit]);
  const clearStack = ready && onShelf && !!filters.stack && !looseView.filter;
  const clearRecent = ready && onShelf && !!filters.recent && !recentView.filter;
  const clearCurrent = ready && !!filters[scope] && !filter;
  useEffect(() => {
    if (clearStack || clearRecent || clearCurrent) {
      setFilters((prev) => ({
        ...prev,
        ...(clearStack && { stack: null }),
        ...(clearRecent && { recent: null }),
        ...(clearCurrent && { [scope]: null }),
      }));
    }
  }, [clearStack, clearRecent, clearCurrent, scope]);
  const page = a.page(id);
  const frame = page && a.frame(page.frame);
  // Keep the existing batch snapshot (including quick scans that finish
  // recognition). Browsing always follows the current collection/filter.
  const grid = selection
    ? selection.ids.filter((k) => a.page(k) && a.page(k).trash === (origin === 'trash'))
    : table ? ids : [];
  const members = new Set(grid);
  const selected = selection?.chosen.filter((k) => members.has(k)) ?? [];
  const transfer = selection ? selected : [id];
  const remember = (k: string) => position((old) => ({ ...old, [location]: { ids, top: k } }));
  function push(to: Screen) {
    if (screen === 'page' && to !== 'create') animateOpen.current = false;
    route((r) => [...r, to]);
  }
  const pop = () => route((r) => (r.length > 1 ? r.slice(0, -1) : r));
  function home() {
    closePage(null);
    setTable(null);
    move(false);
    route(['shelf']);
  }
  function fold(focus?: string) {
    if (!table || table.closing) return;
    if (focus && members.has(focus)) remember(focus);
    setTable({ ...table, closing: true });
  }
  function back() {
    if (preparing.current || closing) return true;
    if (wifi.shown) wifi.close();
    else if (moving) move(false);
    else if (draft) {
      setDraft(null);
      pop();
    } else if (screen === 'page') closePage(top === id ? 'back' : 'fade');
    else if (screen === 'create' || screen === 'settings' || screen === 'history' || screen === 'review')
      pop();
    else if (table) fold();
    else if (routes.length > 1) pop();
    else return false;
    return true;
  }
  useEffect(() => {
    if (screen === 'scan') return;
    const sub = BackHandler.addEventListener('hardwareBackPress', back);
    return () => sub.remove();
  });
  useEffect(() => {
    if (!ready) return;
    if ((screen === 'history' || screen === 'page') && !page) {
      closePage(null);
      setDraft(null);
      move(false);
      route((r) => r.filter((k) => k !== 'page' && k !== 'history'));
    }
    if (screen === 'recent' && !shelf.recent.length) home();
    if (origin === 'book' && !a.books.includes(bookId) && screen !== 'settings') {
      if (page && !page.trash && screen === 'page') route(['shelf', 'recent', 'page']);
      else home();
    }
    if (table && (!grid.length || (table.mode === 'tracking' && table.top !== top))) setTable(null);
  }, [screen, page, ready, table, top, grid.length, shelf.recent.length, origin, a.books, bookId]);
  useEffect(() => {
    if (
      screen === 'page' &&
      page &&
      !closing &&
      !moving &&
      !explaining &&
      !page.trash &&
      !a.cover(id) &&
      (origin === 'quick' || filter) &&
      (origin === 'recent' || page.book === target) &&
      !ids.includes(id)
    )
      closePage('fade');
  }, [screen, page, closing, moving, explaining, a, id, origin, filter, target, ids]);
  async function task(job: () => Promise<void>) {
    if (preparing.current) return;
    preparing.current = true;
    setBusy(true);
    try {
      await job();
    } catch (e) {
      fail(e);
    } finally {
      preparing.current = false;
      setBusy(false);
    }
  }
  const update = (change: (doc: Archive) => Archive, done?: (saved: Archive) => void) =>
    session.change(change).then(done).catch(fail);
  const settings = () => push('settings');
  function finishTransfer(saved: Archive, to: string) {
    setTable(null);
    move(false);
    const inViewer = screen === 'page' || (screen === 'create' && routes.at(-2) === 'page');
    if (origin === STACK && !view(saved).group('').length) {
      // The stack card disappears. Falling back to its neighbour is correct
      // for trash, but a move must land on the actual destination book.
      if (to) shelf.show(to);
      if (!inViewer) return home();
    }
    if (screen === 'create') pop();
    if (inViewer) closePage(to ? 'move' : 'fade');
  }
  function batch(affected: string[], change: { book: string } | { trash: boolean }) {
    const snapshot = affected.map((k) => [k, a.page(k)?.version]);
    const remaining = ids.filter((k) => !affected.includes(k));
    const neighbor = current({ ids, top: screen === 'page' ? id : top }, remaining);
    update(
      (d) => {
        const v = view(d);
        const valid = snapshot.filter(([k, ver]) => v.page(k)?.version === ver).map(([k]) => k);
        if (
          'book' in change &&
          (valid.length !== affected.length || (change.book && !v.books.includes(change.book)))
        )
          throw Error(t('Не удалось перенести лист. Проверь тетрадь.'));
        return moveSheets(d, valid, change);
      },
      (saved) => {
        if (neighbor) remember(neighbor);
        finishTransfer(saved, 'book' in change ? change.book : '');
      },
    );
  }
  function open(k: string, tab: Mode = 'scan') {
    if (ids.includes(k)) remember(k);
    setId(k);
    setMode(tab);
    if (screen !== 'page') {
      animateOpen.current = tab === 'scan' && k === top;
      push('page');
    }
  }
  const act: SheetHandler = (k, image, event) => {
    const p = a.page(k);
    if (event === 'cancelSpread' || event === 'commitSpread') {
      // A fast pinch can send both events in the same React batch. A late
      // pointer-up after Back or resize must never reopen the table.
      setTable((active) => {
        if (active?.mode !== 'tracking' || active.closing) return active;
        return event === 'commitSpread' && active.top === k && k === top
          ? { ...active, mode: 'overview' }
          : { ...active, closing: true };
      });
      return;
    }
    if (!p || p.image !== image || table || moving || draft || busy || closing) return;
    if (k !== (screen === 'page' ? id : top)) return;
    const idx = ids.indexOf(k);
    if (event === 'issue') explain(k);
    if (event === 'open') open(k);
    if (idx >= 0 && screen !== 'page') {
      if (event === 'select') setTable({ mode: 'selection', ids, chosen: [k], top: k });
      if (event === 'spread') setTable({ mode: 'tracking', ids, chosen: [], top: k });
      if (event === 'overview') setTable({ mode: 'overview', ids, chosen: [], top: k });
    }
    if (screen !== 'page' && (event === 'prev' || event === 'next')) {
      const next = neighbor(ids, k, event === 'prev' ? -1 : 1);
      if (next && idx >= 0) remember(next);
    }
    if (!p.trash) {
      if (event === 'trash') batch([k], { trash: true });
      if (event === 'text' && p.answer) open(k, 'text');
      if (event === 'send' && status(k) === 'blank') void recognize([k], settings);
    }
  };
  async function photo() {
    await task(async () => {
      // Keep Scan mounted but paused until both the picker and editor close.
      push('photoPicker');
      try {
        const source = await native.pick(0);
        if (!source) return pop();
        let full = false,
          images;
        try {
          images = await native.prepare(source, false);
        } catch (e) {
          if (!(e instanceof Error) || e.message !== 'Не видны края бумаги') throw e;
          full = true;
          images = await native.prepare(source, true);
        }
        setDraft({ source, full, images: JSON.parse(images) });
      } catch (e) {
        pop();
        throw e;
      }
    });
  }
  function confirm(d: Draft) {
    task(async () => {
      const result = await session.change((old) => addFrame(old, d.source, d.images, d.full));
      setDraft(null);
      setMode('scan');
      const after = view(result);
      const k = after.ids.find((k) => after.page(k).image === d.images[0]);
      if (k) position((prev) => ({ ...prev, 'stack/': { top: k, ids: after.group('') } }));
      setFilters((prev) => ({ ...prev, stack: null }));
      shelf.show(STACK);
      route(['shelf', STACK]);
    });
  }
  function backup(which: 1 | 2) {
    task(async () => {
      const data = await native.pick(which);
      if (!data) return;
      if (which === 1) {
        await session.refresh(true);
        await native.exportFile();
        toast(t('Копия сохранена'));
      } else {
        await session.restore(data);
        toast(t('Архив объединён'));
        home();
      }
    });
  }
  function choices() {
    if (!table) return null;
    const eligible = selected.filter((k) => canRequest(status(k)));
    return (
      <ChoiceGrid
        ids={grid}
        selected={selected}
        initial={table.top}
        browsing={!selection}
        choose={(k) => {
          if (members.has(k)) setTable({ ...table, mode: 'selection', ids, chosen: [k] });
        }}
        explain={explain}
        get={a.page}
        status={status}
        close={() => fold()}
        all={() => setTable({ ...table, chosen: selected.length === grid.length ? [] : grid })}
        toggle={(k) => {
          if (!members.has(k)) return;
          if (!selection) return fold(k);
          setTable({
            ...selection,
            chosen: selected.includes(k) ? selected.filter((id) => id !== k) : [...selected, k],
          });
        }}
      >
        {origin === 'trash' ? (
          <IconButton
            name="restore"
            label={t('Восстановить выбранные')}
            disabled={!selected.length}
            on={() => batch(selected, { trash: false })}
          />
        ) : (
          <>
            <IconButton
              name="move"
              label={t('Перенести')}
              disabled={!selected.length}
              on={() => move(true)}
            />
            <IconButton
              name="send"
              primary
              label={t('Распознать выбранные')}
              disabled={!eligible.length}
              on={() => void recognize(eligible, settings, true)}
            />
            <IconButton
              name="trash"
              danger
              label={t('В корзину')}
              disabled={!selected.length}
              on={() => batch(selected, { trash: true })}
            />
          </>
        )}
      </ChoiceGrid>
    );
  }
  const volume = a.book(bookId);
  function content() {
    if (!ready)
      return (
        <View style={{ flex: 1, justifyContent: 'center' }}>
          {problem ? (
            <Btn label={t('Повторить открытие')} on={reload} />
          ) : (
            <ActivityIndicator color={green} />
          )}
        </View>
      );
    if (wifi.shown) return <WifiPanel wifi={wifi} />;
    if (screen === 'organize') return <Organizer index={a} shelf={shelf} back={back} />;
    if (draft) return <Editor draft={draft} back={back} confirm={confirm} />;
    if (screen === 'photoPicker') return null;
    if (screen === 'settings')
      return (
        <Preferences
          language={interfaceState.preference}
          chooseLanguage={chooseLanguage}
          value={a.settings}
          hasKey={key}
          keyChanged={setKey}
          close={back}
          trash={() => push('trash')}
          queue={queue}
          control={(resume) => session.control(resume).catch(fail)}
          save={(v) => update((old) => patch(old, { settings: v }), pop)}
          exportFile={() => backup(1)}
          exportLogs={() =>
            task(async () => {
              if (await native.pick(3)) toast(t('Логи сохранены'));
            })
          }
          restore={() => backup(2)}
        />
      );
    if (screen === 'create' || screen === 'edit')
      return (
        <BookForm
          manualTrash={a.manualTrash}
          book={screen === 'edit' ? volume : undefined}
          pages={screen === 'edit' ? a.ids.filter((k) => a.page(k).book === bookId && !a.page(k).trash) : []}
          get={a.page}
          trash={() =>
            update(
              (d) => setBookTrash(d, bookId, true),
              () => home(),
            )
          }
          close={back}
          submit={(b) => {
            const k = screen === 'edit' ? bookId : 'b-' + uid();
            const fromMove = !!selection || routes.at(-2) === 'page';
            update(
              (old) => {
                const created = saveBook(old, k, b);
                return fromMove ? moveSheets(created, transfer, { book: k }) : created;
              },
              (saved) => {
                if (fromMove) return finishTransfer(saved, k);
                if (screen === 'create') shelf.show(k);
                pop();
              },
            );
          }}
        />
      );
    if (screen === 'review')
      return (
        <>
          <Header title={t('Проверить')} back={back} />
          <Body>
            {!a.conflicts.length && <Text style={s.sub}>{t('Все изменения разобраны')}</Text>}
            {a.conflicts.map((list) => {
              const [k, field] = list[0].key.split('.');
              return (
                <View style={s.panel} key={list[0].key}>
                  <Text style={s.heading}>
                    {(
                      {
                        manual: t('Номер листа'),
                        book: t('Тетрадь'),
                        answer: t('Текст'),
                        image: t('Скан'),
                        active: t('Разделение'),
                        trash: t('Корзина'),
                        cover: t('Обложка'),
                        turns: t('Поворот'),
                        bin: t('Тетрадь в корзине'),
                      } as Record<string, string>
                    )[field] || field}
                  </Text>
                  {list.map((e) => (
                    <View key={e.id}>
                      {field === 'image' ? (
                        <View style={{ height: 220 }}>
                          <Picture name={e.value} />
                        </View>
                      ) : (
                        <Text style={s.sub}>
                          {field === 'bin'
                            ? e.value
                              ? t('В корзине')
                              : t('На полке')
                            : field === 'turns'
                              ? e.value * 90 + '° ↶'
                              : field === 'book'
                                ? a.book(e.value)?.name || t('Стопка')
                                : typeof e.value === 'string'
                                  ? e.value
                                  : JSON.stringify(e.value)}
                        </Text>
                      )}
                      <Btn
                        label={t('Выбрать')}
                        on={() => update((d) => patch(d, { [k]: { [field]: e.value } }, e.at))}
                      />
                    </View>
                  ))}
                </View>
              );
            })}
          </Body>
        </>
      );
    if (screen === 'history') {
      if (!page) return null;
      const versions = history(doc, id);
      return <History versions={versions} back={back} />;
    }
    return landing();
  }
  function viewer() {
    const versions = history(doc, id);
    return (
      <Viewer
        key={id}
        flight={{
          anchor,
          opening: animateOpen.current,
          closing,
          finish: () => {
            if (stackFinished) home();
            else {
              closePage(null);
              pop();
            }
          },
        }}
        id={id}
        page={page}
        frame={frame}
        state={status(id)}
        issue={problemFor(id)}
        cover={a.cover(id)}
        mode={mode}
        setMode={setMode}
        ids={ids}
        get={a.page}
        status={status}
        act={act}
        back={back}
        move={() => move(true)}
        rotate={() => update((d) => rotateScan(d, id, page.version))}
        restore={() => batch([id], { trash: false })}
        settings={settings}
        recognize={() => void recognize([id], settings, true)}
        history={versions.length ? () => push('history') : undefined}
        number={(manual) => update((d) => patch(d, { [id]: { manual } }))}
        changeCover={() =>
          update(
            (d) => patch(d, { [page.book]: { cover: a.cover(id) ? '' : id } }),
            () => closePage('fade'),
          )
        }
        busy={busy}
        save={(name, original) =>
          task(async () => {
            if (await native.saveImage(name, original)) {
              toast(original ? t('Оригинал сохранён') : t('Скан сохранён'));
            }
          })
        }
        copy={() => {
          if (Number(Platform.Version) < 33) toast(t('Скопировано'));
        }}
      />
    );
  }
  function landing() {
    const phase = !table ? 'deck' : table.closing ? 'closing' : table.mode === 'tracking' ? 'tracking' : 'open';
    return (
      <SheetTable
        style={{ flex: 1 }}
        phase={phase}
        onFolded={() => setTable((old) => (old?.closing || old?.mode === 'tracking' ? null : old))}
      >
        <View
          collapsable={false}
          style={{ flex: 1 }}
          pointerEvents={table && phase !== 'tracking' ? 'none' : 'auto'}
          importantForAccessibility={table ? 'no-hide-descendants' : 'auto'}
        >
          <Landing
            wifi={wifi}
            anchor={anchor}
            covered={viewing}
            origin={stackFinished ? 'shelf' : origin}
            book={target}
            index={a}
            ids={ids}
            top={top}
            status={status}
            act={act}
            close={back}
            settings={settings}
            create={() => push('create')}
            review={() => push('review')}
            shelf={shelf}
            previews={{ stack: looseView.top, recent: recentView.top }}
            organize={() => push('organize')}
            bookOpen={(k) => {
              if (k === RECENT || k === STACK) {
                push(k);
                return;
              }
              book(k);
              push('book');
            }}
            edit={() => push('edit')}
            openCover={() => open(volume.cover)}
            scan={() => {
              captured.current.clear();
              push('scan');
            }}
            filter={filter}
            canFilter={canFilter}
            changeFilter={(v) => setFilters((prev) => ({ ...prev, [scope]: v }))}
            purge={() => session.purge().catch(fail)}
            restoreBook={(k) =>
              update(
                (d) => setBookTrash(d, k, false),
                () => shelf.show(k),
              )
            }
          />
        </View>
        {table && (
          <View
            collapsable={false}
            style={{ position: 'absolute', top: 0, left: 0, right: 0, bottom: 0 }}
            pointerEvents={phase === 'open' ? 'auto' : 'none'}
            importantForAccessibility={phase === 'open' ? 'auto' : 'no-hide-descendants'}
          >
            {choices()}
          </View>
        )}
      </SheetTable>
    );
  }
  const creating = screen === 'create' && routes.at(-2) === 'page';
  const viewing = !!page && (screen === 'page' || creating) && !draft;
  return (
    <View style={s.screen}>
      {issue && (
        <IssuePanel
          issue={issue}
          key={explaining}
          text={a.page(explaining).answer?.text}
          partial={status(explaining) === 'partial'}
          close={() => explain('')}
          settings={() => {
            explain('');
            settings();
          }}
          retry={
            a.page(explaining).trash
              ? undefined
              : () => {
                  explain('');
                  void recognize([explaining], settings, true);
                }
          }
        />
      )}
      {ready && routes.includes('scan') && (
        <Scan
          visible={screen === 'scan'}
          importFile={photo}
          close={() => {
            if (stack.some((k) => captured.current.has(a.page(k).image))) shelf.show(STACK);
            captured.current.clear();
            pop();
          }}
          latest={pending.length ? a.page(pending[0]) : undefined}
          discarded={(name) =>
            !a.ids.some((k) => !a.page(k).trash && a.frame(a.page(k).frame).original === name)
          }
          quick={() => {
            position((current) => ({ ...current, 'quick/': { top: '', ids: [] } }));
            push('quick');
          }}
          save={async (file, images, full) => {
            await session.capture(file, images, full);
            for (const image of images) captured.current.add(image);
          }}
        />
      )}
      {screen !== 'scan' && (
        <View
          collapsable={false}
          style={{ flex: 1 }}
          pointerEvents={viewing ? 'none' : 'auto'}
          importantForAccessibility={viewing ? 'no-hide-descendants' : 'auto'}
        >
          <View style={{ flex: 1, backgroundColor: paper }}>{viewing ? landing() : content()}</View>
        </View>
      )}
      {viewing && (
        <View
          style={{ position: 'absolute', left: 0, right: 0, top: 0, bottom: 0 }}
          importantForAccessibility={creating ? 'no-hide-descendants' : 'auto'}
        >
          {viewer()}
        </View>
      )}
      {viewing && creating && (
        <View style={{ position: 'absolute', left: 0, right: 0, top: 0, bottom: 0, backgroundColor: paper }}>
          {content()}
        </View>
      )}
      {busy && (
        <View
          style={{
            position: 'absolute',
            left: 0,
            top: 0,
            bottom: 0,
            right: 0,
            justifyContent: 'center',
            backgroundColor: '#fffefa55',
          }}
        >
          <ActivityIndicator size="large" color={green} />
        </View>
      )}
      <Modal transparent visible={moving} animationType="slide" onRequestClose={() => move(false)}>
        <View style={{ flex: 1, justifyContent: 'flex-end', backgroundColor: '#12251c88' }}>
          <View
            style={{
              maxHeight: '85%',
              backgroundColor: paper,
              borderTopLeftRadius: 25,
              borderTopRightRadius: 25,
              paddingBottom: 34,
            }}
          >
            <Header title={t('Перенести')}>
              <IconButton name="close" label={t('Закрыть')} on={() => move(false)} />
            </Header>
            <Body>
              {['', ...a.books]
                .filter((k) => transfer.some((id) => a.page(id)?.book !== k))
                .map((k) => (
                  <Btn
                    key={k}
                    label={a.book(k)?.name || t('Стопка')}
                    on={() => batch(transfer, { book: k })}
                  />
                ))}
              <Btn
                label={t('Создать тетрадь')}
                primary
                on={() => {
                  move(false);
                  push('create');
                }}
              />
            </Body>
          </View>
        </View>
      </Modal>
    </View>
  );
}
