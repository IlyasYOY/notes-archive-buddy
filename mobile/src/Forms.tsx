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
import { Book, Library, Settings, models, efforts, templates, defaults, numberOf } from './archive';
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
      'Переместить тетрадь в корзину?',
      '«' +
        book?.name +
        '» можно будет восстановить со всеми листами и обложкой ' +
        (manualTrash ? 'до очистки корзины.' : 'в течение 30 дней.'),
      [
        { text: 'Отмена', style: 'cancel' },
        { text: 'В корзину', style: 'destructive', onPress: trash },
      ],
    );
  return (
    <>
      <Header title={book ? 'Тетрадь' : 'Новая тетрадь'} back={close}>
        {book && <IconButton id="trash-book" name="trash" label="Удалить тетрадь" danger on={remove} />}
      </Header>
      <Body>
        <View style={[s.between, { gap: 16 }]}>
          {book && (
            <Pressable
              testID="pick-cover"
              accessibilityRole="button"
              accessibilityLabel="Выбрать обложку"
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
            <Field placeholder="Название" value={name} change={setName} />
          </View>
        </View>
        <Row>
          {colors.map((c) => (
            <Pressable
              accessibilityLabel={'Цвет ' + c}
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
        <Text style={s.heading}>Подсказка для распознавания</Text>
        <Row>
          {Object.entries(templates).map(([label, v]) => (
            <Btn key={label} label={label} on={() => setPrompt(v)} />
          ))}
        </Row>
        <Field placeholder="Особенности записей в тетради" value={prompt} change={setPrompt} multi />
        <Btn
          primary
          label="Сохранить"
          disabled={!name.trim()}
          on={() => submit({ name: name.trim(), prompt, color, cover })}
        />
      </Body>
      {picking && (
        <Modal visible animationType="slide" onRequestClose={() => show(false)}>
          <View style={s.screen}>
            <Header title="Обложка" back={() => show(false)}>
              {!!cover && (
                <IconButton
                  name="restore"
                  id="reset-cover"
                  label="Вернуть обложку в листы"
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
                    accessibilityLabel={'Лист ' + (numberOf(p) || index + 1 + ' в подборке')}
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
    v.replace(/^gpt-([\d.]+)-(\w)(\w+)$/, (_, n, a, b) => 'GPT-' + n + ' ' + a.toUpperCase() + b);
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
            accessibilityLabel="Закрыть меню"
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
      Alert.alert('Проверь ключ', 'Не удалось сохранить ключ на устройстве.');
    }
  }
  return (
    <>
      <Header title="Настройки" back={close}>
        <IconButton name="trash" id="open-trash" label="Корзина" on={trash} />
      </Header>
      <Body>
        <QueuePanel queue={queue} control={control} />
        <Text style={s.heading}>OpenAI API</Text>
        <Text style={s.sub}>
          {hasKey ? 'Ключ сохранён на телефоне. ' : ''}«Распознать» отправляет сканы в платный API OpenAI.
          Для листа без номера возможен второй платный запрос.
        </Text>
        <Field value={key} change={setKey} placeholder={hasKey ? 'Новый ключ' : 'Ключ API'} secure />
        <Row>
          <Btn
            label={hasKey ? 'Заменить ключ' : 'Сохранить ключ'}
            disabled={!key.trim()}
            on={() => persistKey(key)}
          />
          {hasKey && (
            <Btn
              label="Удалить ключ"
              danger
              quiet
              on={() =>
                Alert.alert('Удалить ключ?', undefined, [
                  { text: 'Отмена' },
                  { text: 'Удалить', onPress: () => persistKey('') },
                ])
              }
            />
          )}
        </Row>
        <Dropdown
          id="model"
          label="Модель"
          value={v.model}
          options={models}
          change={(model) =>
            edit({ ...v, model, effort: model !== models[0] && v.effort === 'none' ? 'medium' : v.effort })
          }
        />
        <Dropdown
          id="effort"
          label="Уровень рассуждения"
          value={v.effort}
          options={efforts.slice(v.model === models[0] ? 0 : 1)}
          change={(effort) => edit({ ...v, effort })}
        />
        <View style={s.between}>
          <Text style={s.heading}>Fast</Text>
          <Switch
            testID="fast-mode"
            value={v.fast}
            onValueChange={(fast) => edit({ ...v, fast })}
            trackColor={{ true: green }}
          />
        </View>
        <Text style={s.heading}>Общая инструкция</Text>
        <Field
          value={v.prompt}
          change={(prompt) => edit({ ...v, prompt })}
          placeholder="Как читать записи"
          multi
        />
        <Btn label="Вернуть стандартную инструкцию" on={() => edit({ ...v, prompt: defaults.prompt })} />
        <Btn testID="save-settings" label="Сохранить настройки" primary on={() => save(v)} />
        <Text style={s.heading}>Резервные копии</Text>
        <Text style={s.sub}>
          Файл содержит фото и тексты без шифрования. Ключ API в копию не входит. Импорт объединит записи с
          архивом на телефоне.
        </Text>
        <Btn label="Создать копию" on={exportFile} />
        <Btn label="Восстановить из файла" on={restore} />
        <Btn testID="export-logs" label="Экспорт логов" on={exportLogs} />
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
        <Text style={[s.heading, { flex: 1 }]}>Распознавание</Text>
        {active && queue.paused === 'user' && (
          <IconButton name="play" label="Продолжить очередь" on={() => control(true)} />
        )}
        {active && <IconButton name="stop" label="Остановить очередь" on={() => control(false)} />}
      </View>
      {active && (
        <Text style={s.sub} testID="queue-progress">
          Обработано {queue.done} из {queue.total}
        </Text>
      )}
      {active && queue.paused === 'key' && <Text style={s.sub}>Очередь ждёт действующий ключ.</Text>}
      {failed && <Text style={s.sub}>Нажми на красный треугольник на листе, чтобы узнать причину сбоя.</Text>}
    </View>
  );
}
