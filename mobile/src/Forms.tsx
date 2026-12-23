import React, { useState } from 'react';
import { Text, View, Switch, Pressable, Alert } from 'react-native';
import { Book, Settings, models, efforts, templates, defaults } from './archive';
import { Btn, Header, Body, Row, Field, styles as s, green, native } from './ui';
const colors = ['#345c53', '#975542', '#3e536c', '#655270', '#82775c', '#b17e34'];
export function BookForm({
  book,
  close,
  submit,
}: {
  book?: Book;
  close: () => void;
  submit: (b: Book) => void;
}) {
  const [name, setName] = useState(book?.name || ''),
    [prompt, setPrompt] = useState(book?.prompt || ''),
    [color, setColor] = useState(book?.color || colors[0]);
  return (
    <>
      <Header title={book ? 'Тетрадь' : 'Новая тетрадь'} back={close} />
      <Body>
        <Field placeholder="Название" value={name} change={setName} />
        <Row>
          {colors.map((c) => (
            <Pressable
              accessibilityLabel={'Цвет ' + c}
              key={c}
              onPress={() => setColor(c)}
              style={{
                width: 41,
                height: 41,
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
          on={() => submit({ name: name.trim(), prompt, color, cover: book?.cover || '' })}
        />
      </Body>
    </>
  );
}
type SettingsProps = {
  value: Settings;
  close: () => void;
  save: (s: Settings) => void;
  exportFile: () => void;
  restore: () => void;
  hasKey: boolean;
  keyChanged: (v: boolean) => void;
};
export function Preferences({
  value,
  close,
  save,
  exportFile,
  restore,
  hasKey,
  keyChanged,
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
      <Header title="Настройки" back={close} />
      <Body>
        <Text style={s.heading}>OpenAI API</Text>
        <Text style={s.sub}>
          {hasKey ? 'Ключ сохранён на телефоне. ' : ''}«Распознать» отправляет выбранные сканы в платный
          API OpenAI.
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
        <Text style={s.heading}>Модель</Text>
        <Row>
          {models.map((m) => (
            <Btn
              key={m}
              primary={v.model === m}
              label={m.replace('gpt-', '').replace('-', ' ')}
              on={() =>
                edit({
                  ...v,
                  model: m,
                  effort: m !== models[0] && v.effort === 'none' ? 'medium' : v.effort,
                })
              }
            />
          ))}
        </Row>
        <Text style={s.heading}>Уровень рассуждения</Text>
        <Row>
          {efforts.slice(v.model === models[0] ? 0 : 1).map((e) => (
            <Btn key={e} primary={v.effort === e} label={e} on={() => edit({ ...v, effort: e })} />
          ))}
        </Row>
        <View style={s.between}>
          <Text style={s.heading}>Fast</Text>
          <Switch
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
        <Btn label="Сохранить настройки" primary on={() => save(v)} />
        <Text style={s.heading}>Резервные копии</Text>
        <Text style={s.sub}>
          Файл содержит фото и тексты без шифрования. Ключ API в копию не входит. Импорт объединит записи
          с архивом на телефоне.
        </Text>
        <Btn label="Создать копию" on={exportFile} />
        <Btn label="Восстановить из файла" on={restore} />
      </Body>
    </>
  );
}
