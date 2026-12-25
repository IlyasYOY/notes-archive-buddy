import React, { useEffect, useState, useRef } from 'react';
import {
  ActivityIndicator,
  Alert,
  BackHandler,
  Clipboard,
  Modal,
  Pressable,
  ScrollView,
  Text,
  View,
  useWindowDimensions,
} from 'react-native';
import {
  addFrame,
  Archive,
  empty,
  media,
  merge,
  parseAnswer,
  patch,
  uid,
  view,
  previous,
  numberOf,
  status,
  instructions,
} from './archive';
import {
  Body,
  Btn,
  Empty,
  Field,
  Header,
  Picture,
  Row,
  Sheets,
  Volume,
  styles as s,
  green,
  ink,
  native,
  paper,
  sand,
} from './ui';
import { BookForm, Preferences } from './Forms';
import { Scan } from './Scan';

type Screen =
  | 'shelf'
  | 'stack'
  | 'book'
  | 'settings'
  | 'edit'
  | 'create'
  | 'scan'
  | 'page'
  | 'import'
  | 'history'
  | 'review';
type Draft = {
  source: string;
  full: boolean;
  turns: number;
  split: number;
  images: string[];
  mode: 'import' | 'rotate' | 'split';
};
const filters = ['Все', 'Без текста', 'Распознано', 'Проверить', 'Корзина'];
const fail = (e: any) => Alert.alert('Не удалось завершить', e?.message || 'Попробуй ещё раз');
const short = (v: any) => (typeof v === 'object' ? JSON.stringify(v) : String(v || '—'));

export default function App() {
  const [doc, setDoc] = useState<Archive>(empty),
    db = useRef(doc);
  const [ready, setReady] = useState(false),
    [key, setKey] = useState(false);
  const [routes, setRoutes] = useState<Screen[]>(['shelf']);
  const screen = routes[routes.length - 1];
  const [book, setBook] = useState(''),
    [id, setId] = useState(''),
    [filter, setFilter] = useState('Все');
  const [selected, select] = useState<string[] | null>(null),
    [moving, move] = useState(false);
  const [toast, notify] = useState(''),
    [destination, dest] = useState('');
  const [tab, show] = useState('Скан'),
    [zoom, enlarge] = useState(false),
    [manual, number] = useState<string | null>(null);
  const [draft, preview] = useState<Draft | null>(null),
    [busy, setBusy] = useState(''),
    [queue, progress] = useState('');
  const lock = useRef(false),
    stop = useRef(false);
  const { height, width } = useWindowDimensions();
  const a = React.useMemo(() => view(doc), [doc]);
  const stack = a.group(''),
    p = a.page(id),
    frame = p && a.frame(p.frame),
    volume = a.book(book);
  const go = (to: Screen) => {
    notify('');
    setRoutes((r) => [...r, to]);
  };
  function home(to: 'stack' | 'shelf' | 'book', target = '') {
    setBook(target);
    notify('');
    setFilter('Все');
    select(null);
    move(false);
    preview(null);
    setRoutes(to === 'book' ? ['shelf', 'book'] : [to]);
  }
  function open(k: string) {
    setId(k);
    number(null);
    show('Скан');
    preview(null);
    go('page');
  }
  function back() {
    if (lock.current) return true;
    if (moving) move(false);
    else if (draft && screen !== 'import') preview(null);
    else if (manual !== null) number(null);
    else if (selected && screen !== 'create') select(null);
    else if (routes.length > 1) {
      preview(null);
      setRoutes((r) => r.slice(0, -1));
    } else if (screen === 'stack') home('shelf');
    else return false;
    return true;
  }
  useEffect(() => {
    if (screen === 'scan') return; // The scanner finishes its pending save before navigating.
    const listener = BackHandler.addEventListener('hardwareBackPress', back);
    return () => listener.remove();
  });
  useEffect(() => {
    Promise.all([native.load(), native.hasKey()])
      .then(async ([raw, has]) => {
        db.current = raw ? JSON.parse(raw) : empty();
        await native.prune(JSON.stringify(media(db.current)));
        setDoc(db.current);
        setKey(has);
        setReady(true);
      })
      .catch(fail);
  }, []);
  useEffect(() => {
    if (!toast) return;
    const t = setTimeout(() => notify(''), 4500);
    return () => clearTimeout(t);
  }, [toast]);
  async function save(next: Archive) {
    await native.save(JSON.stringify(next), JSON.stringify(media(next)));
    db.current = next;
    setDoc(next);
  }
  async function task(label: string, run: () => Promise<void>) {
    if (lock.current) return;
    lock.current = true;
    setBusy(label);
    try {
      await run();
    } catch (e) {
      fail(e);
    } finally {
      lock.current = false;
      setBusy('');
      progress('');
    }
  }
  const update = (fields: Record<string, object>, done?: () => void) =>
    task('Сохраняю…', async () => {
      await save(patch(db.current, fields));
      done?.();
    });
  function batch(ids: string[], change: object, to = '') {
    const ops: Record<string, object> = {};
    for (const k of ids) {
      ops[k] = change;
      if (a.cover(k)) ops[a.page(k).book] = { cover: '' };
    }
    update(ops, () => {
      select(null);
      move(false);
      if (screen === 'page') setRoutes((r) => r.slice(0, -1));
      dest(to);
      notify(to ? 'Перенесено в «' + a.book(to).name + '»' : 'Готово');
    });
  }
  function toggle(k: string) {
    select((prev) => (prev?.includes(k) ? prev.filter((x) => x !== k) : [...(prev || []), k]));
  }
  function recognize(ids: string[]) {
    if (!key) {
      Alert.alert('Добавь ключ OpenAI', 'Сохрани ключ в настройках приложения.', [
        { text: 'Закрыть' },
        {
          text: 'Настройки',
          onPress: () => {
            select(null);
            go('settings');
          },
        },
      ]);
      return;
    }
    stop.current = false;
    task('Распознаю…', async () => {
      for (let i = 0; i < ids.length && !stop.current; i++) {
        const k = ids[i],
          page = a.page(k);
        progress(i + 1 + ' из ' + ids.length);
        const raw = await native.recognize(
          page.image,
          JSON.stringify(instructions(a.settings, a.book(page.book))),
        );
        const answer = parseAnswer(raw, a.settings.model);
        await save(patch(db.current, { [k]: { answer } }));
        if (screen === 'page') show('Текст');
        if (answer.partial) {
          Alert.alert('Ответ неполный', 'Очередь остановлена. Проверь сохранённый текст.');
          break;
        }
      }
      select(null);
    });
  }
  function photo() {
    task('Открываю фото…', async () => {
      const source = await native.pick(0, '[]');
      if (!source) return;
      const d: Draft = { source, mode: 'import', full: false, split: -1, turns: -1, images: [] };
      try {
        d.images = JSON.parse(await native.prepare(source, false, -1, -1, false));
      } catch (e: any) {
        if (e.message !== 'Не видны края бумаги') throw e;
        d.full = true;
        d.images = JSON.parse(await native.prepare(source, true, -1, -1, false));
      }
      preview(d);
      go('import');
    });
  }
  function changePreview(d: Draft) {
    task('Готовлю скан…', async () => {
      d.images = JSON.parse(
        await native.prepare(d.source, d.full, d.turns, d.split, d.mode === 'rotate'),
      );
      preview(d);
    });
  }
  function confirm(d: Draft) {
    task('Сохраняю…', async () => {
      if (d.mode === 'rotate') await save(patch(doc, { [id]: { image: d.images[0] } }));
      else
        await save(addFrame(doc, d.source, d.images, d.full, d.mode === 'split' ? p.frame : undefined));
      preview(null);
      show('Скан');
      if (d.mode !== 'rotate') home('stack');
    });
  }
  function backup(mode: number) {
    task(mode === 1 ? 'Создаю копию…' : 'Проверяю копию…', async () => {
      const result = await native.pick(mode, JSON.stringify(media(doc)));
      if (!result) return;
      if (mode === 1) {
        Alert.alert('Копия сохранена');
        return;
      }
      const incoming = JSON.parse(result);
      const next = merge(doc, incoming.library);
      if (
        !media(incoming.library).every((f) => Object.prototype.hasOwnProperty.call(incoming.hashes, f))
      )
        throw Error('В копии отсутствуют изображения');
      await save(next);
      home('shelf');
      notify('Архив объединён');
      dest('');
    });
  }
  function editor(d: Draft) {
    const rotate = d.mode === 'rotate',
      turns = d.turns < 0 ? -1 - d.turns : d.turns;
    return (
      <>
        <Header title={d.mode === 'import' ? 'Импорт фото' : 'Коррекция'} back={back} />
        <Body>
          <View
            style={{
              height: height * 0.42,
              backgroundColor: sand,
              borderRadius: 14,
              padding: 10,
              flexDirection: 'row',
              gap: 5,
            }}
          >
            {d.images.map((f) => (
              <View key={f} style={{ flex: 1 }}>
                <Picture name={f} />
              </View>
            ))}
          </View>
          <Row>
            <Btn
              label="↶ Влево"
              wide
              on={() =>
                changePreview({ ...d, turns: d.turns < 0 ? -1 - ((turns + 1) % 4) : (turns + 1) % 4 })
              }
            />
            <Btn
              label="Вправо ↷"
              wide
              on={() =>
                changePreview({ ...d, turns: d.turns < 0 ? -1 - ((turns + 3) % 4) : (turns + 3) % 4 })
              }
            />
          </Row>
          {!rotate && (
            <>
              <Row>
                <Btn label="Всё фото" active={d.full} on={() => changePreview({ ...d, full: true })} />
                <Btn label="По краям" active={!d.full} on={() => changePreview({ ...d, full: false })} />
              </Row>
              <Row>
                {[-1, 0, 50].map((v, i) => (
                  <Btn
                    key={v}
                    label={['Авто', 'Лист', 'Разворот'][i]}
                    primary={v < 1 ? d.split === v : d.split > 0}
                    on={() => changePreview({ ...d, split: v })}
                  />
                ))}
              </Row>
              {d.split > 0 && (
                <Row>
                  <Btn
                    label="−"
                    disabled={d.split <= 30}
                    on={() => changePreview({ ...d, split: d.split - 2 })}
                  />
                  <Text style={s.sub}>Сгиб · {d.split}%</Text>
                  <Btn
                    label="+"
                    disabled={d.split >= 70}
                    on={() => changePreview({ ...d, split: d.split + 2 })}
                  />
                </Row>
              )}
              {d.mode === 'split' && (
                <Text style={s.sub}>
                  Прежние сканы, текст и номера останутся в истории. Новые листы появятся в стопке.
                </Text>
              )}
            </>
          )}
          <Row>
            <Btn label="Отмена" on={back} />
            <Btn wide primary label="Сохранить" on={() => confirm(d)} />
          </Row>
        </Body>
      </>
    );
  }
  function page() {
    if (!p) return null;
    const n = numberOf(p),
      history = previous(doc, id),
      current = tab === 'Оригинал' ? frame.original : p.image;
    const original = {
      mode: 'rotate' as const,
      source: p.image,
      full: true,
      split: 0,
      images: [p.image],
      turns: 0,
    };
    return (
      <>
        <Header title={n ? 'Лист ' + n : 'Лист'} back={back}>
          <Text style={s.sub}>{status(p)}</Text>
        </Header>
        <Body>
          <Row>
            {['Скан', 'Оригинал', 'Текст'].map((t) => (
              <Btn label={t} key={t} wide primary={tab === t} on={() => show(t)} />
            ))}
          </Row>
          {tab === 'Текст' ? (
            <View style={s.panel}>
              <Text
                selectable
                style={{ fontFamily: 'monospace', fontSize: 15, color: ink, lineHeight: 23 }}
              >
                {p.answer ? p.answer.text || 'Текста нет' : 'Лист ещё не распознан'}
              </Text>
              {!!p.answer?.text && (
                <Btn
                  label="Скопировать Markdown"
                  on={() => {
                    Clipboard.setString(p.answer!.text);
                    dest('');
                    notify('Скопировано');
                  }}
                />
              )}
            </View>
          ) : (
            <Pressable
              onPress={() => enlarge(true)}
              accessibilityLabel="Увеличить"
              style={{ height: height * 0.49, backgroundColor: sand, borderRadius: 15, padding: 8 }}
            >
              <Picture name={current} />
            </Pressable>
          )}
          <Modal visible={zoom} onRequestClose={() => enlarge(false)}>
            <Header title="Просмотр" back={() => enlarge(false)} />
            <ScrollView horizontal>
              <ScrollView>
                <View style={{ width: width * 2.4, height: width * 3.4 }}>
                  <Picture name={current} />
                </View>
              </ScrollView>
            </ScrollView>
          </Modal>
          {p.trash ? (
            <Btn label="Восстановить" on={() => batch([id], { trash: false })} />
          ) : (
            <>
              <Row>
                <Btn
                  wide
                  primary
                  label={p.answer ? 'Повторить' : 'Распознать'}
                  on={() => recognize([id])}
                />
                <Btn label="Коррекция" on={() => changePreview(original)} />
              </Row>
              {manual === null ? (
                <Btn label={n ? 'Изменить номер' : 'Указать номер'} on={() => number(n)} />
              ) : (
                <>
                  <Field
                    placeholder="Номер на бумаге"
                    numeric
                    value={manual}
                    change={(v) => number(v.replace(/\D/g, '').slice(0, 6))}
                  />
                  <Row>
                    <Btn
                      label="Сохранить номер"
                      on={() => update({ [id]: { manual } }, () => number(null))}
                    />
                    <Btn label="Отмена" on={() => number(null)} />
                  </Row>
                </>
              )}
              {p.book ? (
                <Btn
                  primary={p.answer?.cover}
                  label={a.cover(id) ? 'Вернуть в тетрадь' : 'Сделать обложкой'}
                  on={() =>
                    update({ [p.book]: { cover: a.cover(id) ? '' : id } }, () =>
                      setRoutes((r) => r.slice(0, -1)),
                    )
                  }
                />
              ) : null}
              <Btn label="Перенести" on={() => move(true)} />
              {frame.active.every((k) => stack.includes(k)) && (
                <Btn
                  label="Разделить заново"
                  on={() =>
                    changePreview({
                      source: frame.original,
                      split: 50,
                      full: frame.full,
                      turns: -1,
                      images: [],
                      mode: 'split',
                    })
                  }
                />
              )}
              <Btn label="В корзину" danger on={() => batch([id], { trash: true })} />
            </>
          )}
          {!!history.length && <Btn label="История разделения" on={() => go('history')} />}
        </Body>
      </>
    );
  }
  const cards = (ids: string[], canSelect = false) => (
    <Sheets
      ids={ids}
      get={a.page}
      selected={canSelect ? (selected ?? undefined) : undefined}
      open={canSelect && selected ? toggle : open}
      choose={canSelect ? toggle : undefined}
    />
  );
  function shelf() {
    return (
      <>
        <Header title="Тетради">
          <Btn label="Настройки" quiet on={() => go('settings')} />
          <Btn label="＋" primary on={() => go('create')} />
        </Header>
        <Body>
          {a.conflicts.length > 0 && (
            <Btn label={'Проверить изменения · ' + a.conflicts.length} on={() => go('review')} />
          )}
          {a.books.length ? (
            <View style={s.grid}>
              {a.books.map((k) => {
                const b = a.book(k);
                return (
                  <Volume
                    key={k}
                    book={b}
                    count={a.group(k).length}
                    cover={a.page(b.cover)?.image}
                    open={() => home('book', k)}
                  />
                );
              })}
            </View>
          ) : (
            <Empty
              title="Первая тетрадь"
              text="Создай тетрадь сейчас или начни со сканирования. Новые листы попадут в стопку."
            >
              <Btn label="Создать тетрадь" primary on={() => go('create')} />
            </Empty>
          )}
          {a.ids.length > 0 && (
            <>
              <Text style={s.heading}>Последние сканы</Text>
              {cards(a.ids.filter((k) => !a.page(k).trash && !a.cover(k)).slice(0, 4))}
            </>
          )}
        </Body>
      </>
    );
  }
  function list() {
    const all = a.ids.filter((k) => a.page(k).book === book && !a.cover(k));
    const subset = (f: string) =>
      all.filter((k) => {
        const x = a.page(k);
        return f === 'Корзина' ? x.trash : !x.trash && (f === 'Все' || status(x) === f);
      });
    const visible = subset(filter),
      chosen = selected ?? [],
      pending = chosen.filter((k) => !a.page(k).answer);
    return (
      <>
        <Header title={book ? volume.name : 'Стопка'} back={book ? () => home('shelf') : undefined}>
          {!selected && (
            <Btn label={book ? 'Изменить' : 'Из фото'} quiet on={book ? () => go('edit') : photo} />
          )}
          {!!all.length && (
            <Btn label={selected ? 'Готово' : 'Выбрать'} on={() => select(selected ? null : [])} />
          )}
        </Header>
        <Body>
          {!!volume?.cover && !selected && <Btn label="Открыть обложку" on={() => open(volume.cover)} />}
          {selected ? (
            <View style={s.between}>
              <Text style={s.heading}>Выбрано · {chosen.length}</Text>
              <Btn
                label={chosen.length === visible.length ? '✓ Все' : 'Выбрать все'}
                on={() => select(chosen.length === visible.length ? [] : visible)}
              />
            </View>
          ) : (
            !!all.length && (
              <ScrollView
                horizontal
                showsHorizontalScrollIndicator={false}
                contentContainerStyle={{ gap: 6 }}
              >
                {filters.map((f) => (
                  <Btn
                    key={f}
                    label={f + '  ' + subset(f).length}
                    primary={filter === f}
                    on={() => setFilter(f)}
                  />
                ))}
              </ScrollView>
            )
          )}
          {visible.length ? (
            cards(visible, true)
          ) : (
            <Empty
              title={
                filter !== 'Все' ? 'Здесь пока пусто' : book ? 'Пока нет листов' : 'Стопка разобрана'
              }
              text={
                filter !== 'Все'
                  ? 'Выбери другой фильтр.'
                  : book
                    ? 'Перенеси листы из стопки в эту тетрадь.'
                    : 'Отсканируй разворот или добавь фото.'
              }
            />
          )}
        </Body>
        {selected && (
          <View style={{ padding: 12, gap: 8, backgroundColor: paper }}>
            {filter === 'Корзина' ? (
              <Btn
                label="Восстановить"
                disabled={!chosen.length}
                on={() => batch(chosen, { trash: false })}
              />
            ) : (
              <>
                <Row>
                  <Btn label="Перенести" wide primary disabled={!chosen.length} on={() => move(true)} />
                  <Btn
                    label="В корзину"
                    danger
                    disabled={!chosen.length}
                    on={() => batch(chosen, { trash: true })}
                  />
                </Row>
                <Btn
                  label={'Распознать · ' + pending.length}
                  disabled={!pending.length}
                  on={() => recognize(pending)}
                />
              </>
            )}
          </View>
        )}
      </>
    );
  }
  function content() {
    if (!ready)
      return (
        <View style={{ flex: 1, justifyContent: 'center' }}>
          <ActivityIndicator color={green} />
        </View>
      );
    if (draft) return editor(draft);
    if (screen === 'scan')
      return (
        <Scan
          close={() => setRoutes((r) => r.slice(0, -1))}
          stack={() => home('stack')}
          save={(file, images) => save(addFrame(db.current, file, images, false))}
        />
      );
    if (screen === 'shelf') return shelf();
    if (screen === 'settings')
      return (
        <Preferences
          value={a.settings}
          hasKey={key}
          keyChanged={setKey}
          close={back}
          save={(v) => update({ settings: v }, () => setRoutes((r) => r.slice(0, -1)))}
          exportFile={() => backup(1)}
          restore={() => backup(2)}
        />
      );
    if (screen === 'create' || screen === 'edit')
      return (
        <BookForm
          book={screen === 'edit' ? volume : undefined}
          close={back}
          submit={(b) => {
            const k = screen === 'edit' ? book : 'b-' + uid();
            update({ [k]: b }, () => {
              setRoutes((r) => r.slice(0, -1));
              if (selected || routes[routes.length - 2] === 'page') move(true);
            });
          }}
        />
      );
    if (screen === 'page') return page();
    if (screen === 'history')
      return (
        <>
          <Header title="История" back={back} />
          <Body>
            {previous(doc, id).map((k) => {
              const old = a.page(k);
              return (
                <View key={k} style={s.panel}>
                  <View style={{ height: 320 }}>
                    <Picture name={old.image} />
                  </View>
                  <Text style={s.sub}>
                    {numberOf(old)} · {status(old)}
                  </Text>
                  <Text selectable style={{ color: ink }}>
                    {old.answer?.text}
                  </Text>
                </View>
              );
            })}
          </Body>
        </>
      );
    if (screen === 'review')
      return (
        <>
          <Header title="Проверить" back={back} />
          <Body>
            {!a.conflicts.length && <Text style={s.sub}>Все изменения разобраны</Text>}
            {a.conflicts.map((list) => {
              const [k, field] = list[0].key.split('.');
              return (
                <View style={s.panel} key={list[0].key}>
                  {a.page(k)?.image && (
                    <View style={{ height: 180 }}>
                      <Picture name={a.page(k).image} />
                    </View>
                  )}
                  <Text style={s.heading}>
                    {(
                      {
                        manual: 'Номер листа',
                        book: 'Тетрадь',
                        answer: 'Текст',
                        image: 'Скан',
                        active: 'Разделение',
                        trash: 'Корзина',
                      } as Record<string, string>
                    )[field] || field}
                  </Text>
                  {list.map((e) => (
                    <View key={e.id}>
                      {field === 'image' ? (
                        <View style={{ height: 240 }}>
                          <Picture name={e.value} />
                        </View>
                      ) : (
                        <Text style={s.sub}>
                          {field === 'book' ? a.book(e.value)?.name || 'Стопка' : short(e.value)}
                        </Text>
                      )}
                      <Btn label="Выбрать" on={() => update({ [k]: { [field]: e.value } })} />
                    </View>
                  ))}
                </View>
              );
            })}
          </Body>
        </>
      );
    return list();
  }
  const transfer = selected || [id];
  return (
    <View style={s.screen}>
      {content()}
      {!!toast && (
        <View style={s.toast}>
          <Text style={{ flex: 1, color: 'white' }}>{toast}</Text>
          {!!destination && <Btn label="Открыть" on={() => home('book', destination)} />}
        </View>
      )}
      {ready && !selected && ['shelf', 'stack', 'book'].includes(screen) && (
        <View style={s.dock}>
          <Btn
            label="Тетради"
            wide
            quiet={screen === 'stack'}
            active={screen !== 'stack'}
            on={() => home('shelf')}
          />
          <Btn label="Скан" wide primary on={() => go('scan')} />
          <Btn
            label={'Стопка' + (stack.length ? ' ' + stack.length : '')}
            wide
            quiet={screen !== 'stack'}
            active={screen === 'stack'}
            on={() => home('stack')}
          />
        </View>
      )}
      <Modal visible={moving} transparent animationType="slide" onRequestClose={() => move(false)}>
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
            <Header title="Перенести">
              <Btn quiet label="Закрыть" on={() => move(false)} />
            </Header>
            <Body>
              {['', ...a.books]
                .filter((k) => transfer.some((t) => a.page(t)?.book !== k))
                .map((k) => (
                  <Btn
                    key={k}
                    label={a.book(k)?.name || 'Стопка'}
                    on={() => batch(transfer, { book: k }, k)}
                  />
                ))}
              <Btn
                primary
                label="Создать тетрадь"
                on={() => {
                  move(false);
                  go('create');
                }}
              />
            </Body>
          </View>
        </View>
      </Modal>
      {!!busy && (
        <View
          style={{
            position: 'absolute',
            top: 0,
            bottom: 0,
            left: 0,
            right: 0,
            backgroundColor: '#14231d77',
            alignItems: 'center',
            justifyContent: 'center',
          }}
        >
          <View style={s.panel}>
            <ActivityIndicator color={green} />
            <Text style={s.heading}>
              {busy} {queue}
            </Text>
            {!!queue && (
              <Btn
                label="Остановить очередь"
                on={() => {
                  stop.current = true;
                }}
              />
            )}
          </View>
        </View>
      )}
    </View>
  );
}
