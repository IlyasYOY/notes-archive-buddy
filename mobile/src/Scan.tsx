import React, { useEffect, useRef, useState } from 'react';
import {
  AppState,
  BackHandler,
  DeviceEventEmitter,
  PermissionsAndroid,
  requireNativeComponent,
  Text,
  useWindowDimensions,
  Vibration,
  View,
  ViewProps,
} from 'react-native';
import { Btn, Header, native, Picture, Row, styles as s, green } from './ui';

const Camera = requireNativeComponent<ViewProps & { front: boolean; receipt: string }>('BuddyScanner');
const neutral = '#17241eed',
  warning = '#764a18f0';
// Camera events carry stage names. Wording can change independently of capture and controls.
const hints = {
  START: ['Включаю камеру…', neutral],
  PERMISSION: ['Разреши доступ к камере в настройках Android', warning],
  SEARCH: ['Покажи лист целиком', neutral],
  DARK: ['Добавь света или убери тень', warning],
  CONTRAST: ['Положи лист на контрастный фон', warning],
  EDGES: ['Покажи все края листа', warning],
  LEFT: ['Покажи левый край листа', warning],
  RIGHT: ['Покажи правый край листа', warning],
  TOP: ['Покажи верхний край листа', warning],
  BOTTOM: ['Покажи нижний край листа', warning],
  BLUR: ['Дождись резкости', warning],
  BLOCKED: ['Убери то, что закрывает лист', warning],
  HOLD: ['Не двигай телефон', neutral],
  TRACKING: ['Уточняю границы…', neutral],
  PROCESSING: ['Обрабатываю…', neutral],
  SAVED: ['Готово. Можно листать дальше', green],
  DUPLICATE: ['Уже снято. Можно листать дальше', green],
  CAMERA_ERROR: ['Камера недоступна. Смени камеру', warning],
  SHOT_ERROR: ['Не удалось снять. Держи телефон ровно', warning],
  PREPARE_ERROR: ['Не удалось выровнять лист. Покажи все углы', warning],
  SAVE_ERROR: ['Не удалось сохранить снимок', warning],
} as const;

export function Scan({
  save,
  close,
  stack,
}: {
  save: (name: string, pages: string[]) => Promise<void>;
  close: () => void;
  stack: () => void;
}) {
  const [ready, setReady] = useState(false),
    [front, setFront] = useState(false),
    [receipt, setReceipt] = useState('');
  const [stage, setStage] = useState<keyof typeof hints>('START'),
    [last, setLast] = useState<string[]>([]);
  const [hint, color] = hints[stage];
  const { width, height } = useWindowDimensions();
  const wide = width > height * 1.6;
  // CameraX starts the exposure before buddyShot delivers the file. Keep the
  // camera mounted through both that interval and the archive transaction.
  const processing = useRef(false);
  const deferredExit = useRef<(() => void) | null>(null);
  function leave(destination: () => void) {
    if (deferredExit.current) return;
    deferredExit.current = destination;
    if (!processing.current) destination();
  }
  function failed() {
    processing.current = false;
    deferredExit.current = null;
  }
  const saveRef = useRef(save);
  saveRef.current = save;
  useEffect(() => {
    let active = true;
    let cameraStarted = false;
    PermissionsAndroid.request(PermissionsAndroid.PERMISSIONS.CAMERA).then((v) => {
      if (!active) return;
      if (v === 'granted') {
        cameraStarted = true;
        setReady(true);
      } else setStage('PERMISSION');
    });
    const state = AppState.addEventListener('change', (status) => {
      if (cameraStarted && status === 'background') leave(close);
    });
    const back = BackHandler.addEventListener('hardwareBackPress', () => {
      leave(close);
      return true;
    });
    const updates = DeviceEventEmitter.addListener('buddyHint', (next: keyof typeof hints) => {
      if (next === 'PROCESSING') processing.current = true;
      if (next === 'SHOT_ERROR' || next === 'CAMERA_ERROR') failed();
      setStage(next);
    });
    const shot = DeviceEventEmitter.addListener(
      'buddyShot',
      async ({ name, outline }: { name: string; outline: number[] }) => {
        try {
          const pages = JSON.parse(await native.prepareScan(name, outline));
          await saveRef.current(name, pages);
          if (!active) return;
          processing.current = false;
          if (deferredExit.current) {
            deferredExit.current();
            return;
          }
          setReceipt('ok:' + name);
          setLast(pages);
          Vibration.vibrate(65);
        } catch (error) {
          if (active) {
            failed();
            setReceipt('error:' + name);
            setStage(
              error instanceof Error && error.message === 'Не видны края бумаги'
                ? 'PREPARE_ERROR'
                : 'SAVE_ERROR',
            );
          }
        }
      },
    );
    return () => {
      active = false;
      state.remove();
      back.remove();
      updates.remove();
      shot.remove();
    };
  }, []);
  return (
    <View style={s.screen}>
      <Header title="Скан">
        <Btn label="Готово" quiet on={() => leave(close)} />
      </Header>
      <View style={{ flex: 1, backgroundColor: '#14231d', justifyContent: 'center' }}>
        {ready && <Camera key={String(front)} style={{ flex: 1 }} front={front} receipt={receipt} />}
        <View
          style={{
            position: 'absolute',
            ...(wide ? { left: 8, maxWidth: '21%' } : { bottom: 18, maxWidth: '90%' }),
            alignSelf: 'center',
            backgroundColor: color,
            paddingVertical: 10,
            paddingHorizontal: 16,
            borderRadius: 9,
          }}
        >
          <Text
            accessibilityLiveRegion="polite"
            style={{ color: 'white', fontSize: 15, textAlign: 'center', fontWeight: '500' }}
          >
            {hint}
          </Text>
        </View>
      </View>
      <View style={[s.between, { padding: 12, flexWrap: 'wrap' }]}>
        <Row>
          {last.map((name) => (
            <View key={name} style={{ width: 34, height: 48 }}>
              <Picture name={name} />
            </View>
          ))}
        </Row>
        <Btn
          label="Сменить камеру"
          quiet
          on={() => {
            setStage('START');
            setFront(!front);
          }}
          disabled={!ready || stage === 'PROCESSING'}
        />
        <Btn label="В стопку" primary on={() => leave(stack)} />
      </View>
    </View>
  );
}
