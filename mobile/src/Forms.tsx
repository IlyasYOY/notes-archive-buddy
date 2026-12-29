import { t, Preference, effortLabel } from './language';
import { useEffect, useRef, useState } from 'react';
import { Icon, IconButton } from './Icon';
import { Queue } from './session';
import {
  Text,
  View,
  Switch,
  Pressable,
  Alert,
  Modal,
  FlatList,
  ScrollView,
  useWindowDimensions,
  Keyboard,
  StyleSheet,
} from 'react-native';
import { Book, Library, Settings, models, efforts, templates, numberOf } from './archive';
import {
  Btn,
  Header,
  Body,
  Row,
  Field,
  styles as s,
  green,
  native,
  Picture,
  sand,
  paper,
  ink,
  wash,
} from './ui';
const colors = ['#345c53', '#975542', '#3e536c', '#655270', '#82775c', '#b17e34'];
export function BookForm({
  book,
  manualTrash,
  pages,
  get,
  trash,
  close,
  submit,
}: {
  book?: Book;
  manualTrash?: boolean;
  pages: string[];
  get: Library['page'];
  trash: () => void;
  close: () => void;
  submit: (b: Book) => void;
}) {
  const [name, setName] = useState(book?.name || ''),
    [prompt, setPrompt] = useState(book?.prompt || ''),
    [color, setColor] = useState(book?.color || colors[0]);
  const [cover, choose] = useState(book?.cover || '');
  const [picking, show] = useState(false);
  const remove = () =>
    Alert.alert(
      t('Переместить тетрадь в корзину?'),
      (manualTrash
        ? t('«%s» можно будет восстановить со всеми листами и обложкой до очистки корзины.')
        : t('«%s» можно будет восстановить со всеми листами и обложкой в течение 30 дней.')
      ).replace('%s', () => book?.name ?? ''),
      [
        { text: t('Отмена'), style: 'cancel' },
        { text: t('В корзину'), style: 'destructive', onPress: trash },
      ],
    );
  return (
    <>
      <Header title={book ? t('Тетрадь') : t('Новая тетрадь')} back={close}>
        {book && <IconButton id="trash-book" name="trash" label={t('Удалить тетрадь')} danger on={remove} />}
      </Header>
      <Body>
        <View style={[s.between, { gap: 16 }]}>
          {book && (
            <Pressable
              testID="pick-cover"
              accessibilityRole="button"
              accessibilityLabel={t('Выбрать обложку')}
              accessibilityState={{ disabled: !pages.length }}
              disabled={!pages.length}
              onPress={() => show(true)}
              style={({ pressed }) => ({
                opacity: pressed ? 0.7 : 1,
                backgroundColor: color,
                borderRadius: 8,
                width: 76,
                height: 102,
                overflow: 'hidden',
                alignItems: 'center',
                justifyContent: 'center',
              })}
            >
              {cover && get(cover) ? (
                <Picture name={get(cover).image} turns={get(cover).turns} />
              ) : (
                <Icon name="cover" size={32} color={paper} />
              )}
              {!!pages.length && (
                <View
                  style={{
                    position: 'absolute',
                    right: 4,
                    bottom: 4,
                    padding: 5,
                    backgroundColor: paper,
                    borderRadius: 15,
                  }}
                >
                  <Icon name="original" size={16} />
                </View>
              )}
            </Pressable>
          )}
          <View style={{ flex: 1 }}>
            <Field placeholder={t('Название')} value={name} change={setName} />
          </View>
        </View>
        <Row>
          {colors.map((c) => (
            <Pressable
              accessibilityLabel={t('Цвет ') + c}
              key={c}
              onPress={() => setColor(c)}
              style={{
                width: 48,
                height: 48,
                borderRadius: 21,
                alignItems: 'center',
                justifyContent: 'center',
                backgroundColor: c,
              }}
            >
              <Text style={{ color: 'white', fontSize: 20 }}>{c === color ? '✓' : ''}</Text>
            </Pressable>
          ))}
        </Row>
        <Text style={s.heading}>{t('Подсказка для распознавания')}</Text>
        <Row>
          {Object.entries(templates).map(([label, v]) => (
            <Btn key={label} label={label === 'Испанский' ? t('Испанский') : label} on={() => setPrompt(v)} />
          ))}
        </Row>
        <Field placeholder={t('Особенности записей в тетради')} value={prompt} change={setPrompt} multi />
        <Btn
          primary
          label={t('Сохранить')}
          disabled={!name.trim()}
          on={() => submit({ name: name.trim(), prompt, color, cover })}
        />
      </Body>
      {picking && (
        <Modal visible animationType="slide" onRequestClose={() => show(false)}>
          <View style={s.screen}>
            <Header title={t('Обложка')} back={() => show(false)}>
              {!!cover && (
                <IconButton
                  name="restore"
                  id="reset-cover"
                  label={t('Вернуть обложку в листы')}
                  on={() => {
                    choose('');
                    show(false);
                  }}
                />
              )}
            </Header>
            <FlatList
              data={pages}
              numColumns={3}
              contentContainerStyle={{ paddingHorizontal: 12, paddingBottom: 20 }}
              keyExtractor={(k) => k}
              renderItem={({ item: k, index }) => {
                const p = get(k);
                return (
                  <Pressable
                    testID={'cover-' + k}
                    accessibilityRole="button"
                    accessibilityLabel={t('Лист ') + (numberOf(p) || index + 1 + t(' в подборке'))}
                    accessibilityState={{ selected: k === cover }}
                    style={{ width: '33.333%', padding: 5 }}
                    onPress={() => {
                      choose(k);
                      show(false);
                    }}
                  >
                    <View
                      style={[
                        s.sheet,
                        {
                          backgroundColor: sand,
                          borderWidth: 2,
                          borderColor: k === cover ? green : 'transparent',
                          padding: 3,
                        },
                      ]}
                    >
                      <Picture name={p.image} turns={p.turns} />
                      {k === cover && (
                        <View
                          style={{
                            position: 'absolute',
                            right: 4,
                            top: 4,
                            padding: 4,
                            borderRadius: 15,
                            backgroundColor: green,
                          }}
                        >
                          <Icon name="check" color="white" size={16} />
                        </View>
                      )}
                    </View>
                  </Pressable>
                );
              }}
            />
          </View>
        </Modal>
      )}
    </>
  );
}
function Dropdown({
  id,
  label,
  value,
  options,
  change,
}: {
  id: string;
  label: string;
  value: string;
  options: string[];
  change: (v: string) => void;
}) {
  const anchor = useRef<View>(null);
  const { height, width } = useWindowDimensions();
  const [menu, set] = useState<{ top: number; left: number; width: number } | null>(null);
  const [expanded, expand] = useState(false);
  const close = () => {
    expand(false);
    set(null);
  };
  const title = (v: string) =>
    id === 'effort'
      ? effortLabel(v)
      : v.replace(/^gpt-([\d.]+)-(\w)(\w+)$/, (_, n, a, b) => 'GPT-' + n + ' ' + a.toUpperCase() + b);
  function open() {
    Keyboard.dismiss();
    expand(true);
  }
  useEffect(() => {
    if (!expanded) return;
    let live = true;
    // Keyboard and configuration changes can move the anchor while the
    // dialog is open. Re-read it after the new window has laid out.
    const tick = requestAnimationFrame(() =>
      anchor.current?.measureInWindow((x, y, w, h) => {
        if (!live) return;
        const size = Math.min(height - 40, options.length * 48 + 12);
        const below = y + h + 4;
        const top =
          below + size <= height - 20
            ? below
            : y - size - 4 >= 20
              ? y - size - 4
              : Math.max(20, height - size - 20);
        set({ top, left: x, width: w });
      }),
    );
    return () => {
      live = false;
      cancelAnimationFrame(tick);
    };
  }, [expanded, height, width, options.length]);
  return (
    <View style={{ gap: 7 }}>
      <Text style={s.heading}>{label}</Text>
      <Pressable
        ref={anchor}
        accessibilityRole="combobox"
        accessibilityLabel={label + ', ' + title(value)}
        accessibilityState={{ expanded }}
        testID={'choose-' + id}
        onPress={open}
        style={({ pressed }) => [s.field, s.between, pressed && { backgroundColor: wash }]}
      >
        <Text style={{ color: ink, fontSize: 16, flex: 1 }}>{title(value)}</Text>
        <Icon name="down" size={20} />
      </Pressable>
      {menu && (
        <Modal transparent visible onRequestClose={close} animationType="fade">
          <Pressable
            style={[StyleSheet.absoluteFill, { backgroundColor: '#142b241c' }]}
            accessibilityLabel={t('Закрыть меню')}
            onPress={close}
          />
          <View
            style={{
              position: 'absolute',
              ...menu,
              maxWidth: width - 32,
              maxHeight: Math.max(0, Math.min(height - 40, height - menu.top - 12)),
              backgroundColor: paper,
              borderRadius: 16,
              padding: 6,
              elevation: 7,
            }}
          >
            <ScrollView accessibilityRole="menu" keyboardShouldPersistTaps="handled">
              {options.map((v) => (
                <Pressable
                  key={v}
                  accessibilityRole="menuitem"
                  testID={id + '-' + v}
                  accessibilityLabel={title(v)}
                  accessibilityState={{ selected: value === v }}
                  onPress={() => {
                    change(v);
                    close();
                  }}
                  style={({ pressed }) => [
                    s.between,
                    {
                      minHeight: 48,
                      paddingHorizontal: 12,
                      borderRadius: 10,
                      backgroundColor: value === v || pressed ? wash : paper,
                    },
                  ]}
                >
                  <Text
                    style={{
                      color: value === v ? green : ink,
                      fontWeight: value === v ? '600' : '400',
                      fontSize: 16,
                      flex: 1,
                    }}
                  >
                    {title(v)}
                  </Text>
                  {value === v && <Icon name="check" size={19} />}
                </Pressable>
              ))}
            </ScrollView>
          </View>
        </Modal>
      )}
    </View>
  );
}
type SettingsProps = {
  language: Preference;
  chooseLanguage: (value: Preference) => void;
  value: Settings;
  close: () => void;
  save: (s: Settings) => void;
  exportFile: () => void;
  exportLogs: () => void;
  restore: () => void;
  hasKey: boolean;
  keyChanged: (v: boolean) => void;
  trash: () => void;
  queue: Queue;
  control: (resume: boolean) => void;
};
export function Preferences({
  language,
  chooseLanguage,
  value,
  close,
  save,
  exportFile,
  exportLogs,
  restore,
  hasKey,
  keyChanged,
  trash,
  queue,
  control,
}: SettingsProps) {
  const [v, edit] = useState(value),
    [key, setKey] = useState('');
  async function persistKey(token: string) {
    try {
      keyChanged(await native.setKey(token.trim()));
      setKey('');
    } catch {
      Alert.alert(t('Проверь ключ'), t('Не удалось сохранить ключ на устройстве.'));
    }
  }
  return (
    <>
      <Header title={t('Настройки')} back={close}>
        <IconButton name="trash" id="open-trash" label={t('Корзина')} on={trash} />
      </Header>
      <Body>
        <View style={[s.between, { flexWrap: 'wrap', rowGap: 4 }]}>
          <Text style={s.heading}>{t('Язык')}</Text>
          <View
            accessibilityRole="radiogroup"
            accessibilityLabel={t('Язык')}
            style={{ flexDirection: 'row', flexWrap: 'wrap', maxWidth: '100%', backgroundColor: sand, borderRadius: 14 }}
          >
            {(['system', 'en', 'ru'] as const).map((code) => (
              <Pressable
                key={code}
                testID={'language-' + code}
                accessibilityRole="radio"
                accessibilityState={{ checked: language === code }}
                onPress={() => chooseLanguage(code)}
                style={{
                  minHeight: 48,
                  paddingHorizontal: 9,
                  justifyContent: 'center',
                  borderRadius: 14,
                  backgroundColor: language === code ? green : 'transparent',
                }}
              >
                <Text style={{ fontSize: 15, fontWeight: '600', color: language === code ? 'white' : ink }}>
                  {code === 'system' ? t('Системный') : code === 'en' ? 'English' : 'Русский'}
                </Text>
              </Pressable>
            ))}
          </View>
        </View>
        <QueuePanel queue={queue} control={control} />
        <Text style={s.heading}>OpenAI API</Text>
        <Text style={s.sub}>
          {hasKey ? t('Ключ сохранён на телефоне. ') : ''}
          {t(
            '«Распознать» отправляет сканы в платный API OpenAI. Для листа без номера возможен второй платный запрос.',
          )}
        </Text>
        <Field value={key} change={setKey} placeholder={hasKey ? t('Новый ключ') : t('Ключ API')} secure />
        <Row>
          <Btn
            label={hasKey ? t('Заменить ключ') : t('Сохранить ключ')}
            disabled={!key.trim()}
            on={() => persistKey(key)}
          />
          {hasKey && (
            <Btn
              label={t('Удалить ключ')}
              danger
              quiet
              on={() =>
                Alert.alert(t('Удалить ключ?'), undefined, [
                  { text: t('Отмена') },
                  { text: t('Удалить'), onPress: () => persistKey('') },
                ])
              }
            />
          )}
        </Row>
        <Dropdown
          id="model"
          label={t('Модель')}
          value={v.model}
          options={models}
          change={(model) =>
            edit({ ...v, model, effort: model !== models[0] && v.effort === 'none' ? 'medium' : v.effort })
          }
        />
        <Dropdown
          id="effort"
          label={t('Уровень рассуждения')}
          value={v.effort}
          options={efforts.slice(v.model === models[0] ? 0 : 1)}
          change={(effort) => edit({ ...v, effort })}
        />
        <View style={s.between}>
          <Text style={s.heading}>Fast</Text>
          <Switch
            accessibilityLabel="Fast"
            testID="fast-mode"
            value={v.fast}
            onValueChange={(fast) => edit({ ...v, fast })}
            trackColor={{ true: green }}
          />
        </View>
        <Text style={s.heading}>{t('Общая инструкция')}</Text>
        <Field
          testID="general-instructions"
          value={v.prompt}
          change={(prompt) => edit({ ...v, prompt })}
          placeholder={t('Необязательно')}
          multi
        />
        <Btn testID="save-settings" label={t('Сохранить настройки')} primary on={() => save(v.prompt.trim() ? v : { ...v, prompt: '' })} />
        <Text style={s.heading}>{t('Резервные копии')}</Text>
        <Text style={s.sub}>
          {t(
            'Файл содержит фото и тексты без шифрования. Ключ API в копию не входит. Импорт объединит записи с архивом на телефоне.',
          )}
        </Text>
        <Btn label={t('Создать копию')} on={exportFile} />
        <Btn label={t('Восстановить из файла')} on={restore} />
        <Btn testID="export-logs" label={t('Экспорт логов')} on={exportLogs} />
      </Body>
    </>
  );
}

function QueuePanel({ queue, control }: { queue: Queue; control: (resume: boolean) => void }) {
  const active = queue.jobs.some((j) => j.state === 'waiting' || j.state === 'sending');
  const failed = queue.jobs.some((j) => j.state === 'error');
  if (!active && !failed) return null;
  return (
    <View style={s.panel} testID="queue">
      <View style={s.between}>
        <Text style={[s.heading, { flex: 1 }]}>{t('Распознавание')}</Text>
        {active && queue.paused === 'user' && (
          <IconButton name="play" label={t('Продолжить очередь')} on={() => control(true)} />
        )}
        {active && <IconButton name="stop" label={t('Остановить очередь')} on={() => control(false)} />}
      </View>
      {active && (
        <Text style={s.sub} testID="queue-progress">
          {t('Обработано %d из %d').replace('%d', String(queue.done)).replace('%d', String(queue.total))}
        </Text>
      )}
      {active && queue.paused === 'key' && <Text style={s.sub}>{t('Очередь ждёт действующий ключ.')}</Text>}
      {failed && (
        <Text style={s.sub}>{t('Нажми на красный треугольник на листе, чтобы узнать причину сбоя.')}</Text>
      )}
    </View>
  );
}
