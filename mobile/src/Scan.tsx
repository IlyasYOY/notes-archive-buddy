import { t } from './language';
import { ComponentRef, useEffect, useRef, useState } from 'react';
import {
  AppState,
  BackHandler,
  DeviceEventEmitter,
  findNodeHandle,
  Linking,
  PermissionsAndroid,
  Pressable,
  requireNativeComponent,
  StyleSheet,
  Text,
  UIManager,
  useWindowDimensions,
  Vibration,
  View,
  ViewProps,
} from 'react-native';
import { Icon, IconButton, IconName } from './Icon';
import { native, Picture, green } from './ui';

const Camera = requireNativeComponent<
  ViewProps & { front: boolean; receipt: string; pause: string; discarded: string }
>('BuddyScanner');
const torchActions = {
  OFF: 'Включить подсветку',
  ON: 'Выключить подсветку',
  PENDING: 'Переключаю подсветку',
  ERROR: 'Не удалось выключить подсветку. Повторить',
} as const;
type Torch = { state: 'HIDDEN' | keyof typeof torchActions; version: number };
const neutral = '#17241eed',
  warning = '#764a18f0';
const hints = {
  START: ['camera', 'Включаю камеру', neutral],
  PERMISSION: ['settings', 'Разреши доступ к камере в настройках Android', warning],
  SEARCH: ['bounds', 'Покажи лист целиком', neutral],
  DARK: ['light', 'Добавь света или убери тень', warning],
  CONTRAST: ['contrast', 'Положи лист на контрастный фон', warning],
  EDGES: ['bounds', 'Покажи все края листа', warning],
  LEFT: ['edgeLeft', 'Покажи левый край листа', warning],
  RIGHT: ['edgeRight', 'Покажи правый край листа', warning],
  TOP: ['edgeTop', 'Покажи верхний край листа', warning],
  BOTTOM: ['edgeBottom', 'Покажи нижний край листа', warning],
  BLUR: ['focus', 'Дождись резкости', warning],
  BLOCKED: ['blocked', 'Убери то, что закрывает лист', warning],
  HOLD: ['hold', 'Не двигай телефон', neutral],
  TRACKING: ['focus', 'Уточняю границы', neutral],
  PROCESSING: ['waiting', 'Обрабатываю', neutral],
  SAVED: ['check', 'Готово. Можно листать дальше', green],
  DUPLICATE: ['next', 'Уже снято. Можно листать дальше', green],
  CAMERA_ERROR: ['error', 'Камера недоступна. Смени камеру', warning],
  SHOT_ERROR: ['error', 'Не удалось снять. Держи телефон ровно', warning],
  PREPARE_ERROR: ['bounds', 'Покажи все углы листа', warning],
  SAVE_ERROR: ['error', 'Не удалось сохранить снимок', warning],
} as const satisfies Record<string, readonly [IconName, string, string]>;
type Stage = keyof typeof hints;
type Destination = 'close' | 'quick' | 'importFile';
type Props = {
  visible: boolean;
  latest?: { image: string; turns?: number };
  discarded: (filename: string) => boolean;
  save: (name: string, pages: string[]) => Promise<void>;
  close: () => void;
  quick: () => void;
  importFile: () => void;
};

export function Scan(props: Props) {
  const { visible, latest } = props;
  const [ready, setReady] = useState(false);
  const [front, setFront] = useState(false);
  const [torch, setTorch] = useState<Torch>({ state: 'HIDDEN', version: 0 });
  const camera = useRef<ComponentRef<typeof Camera>>(null);
  const [receipt, setReceipt] = useState('');
  const [lastSource, justSaved] = useState('');
  const [stage, hint] = useState<Stage>('START');
  const [inactive, suspend] = useState(false);
  const [destination, transition] = useState<Destination | ''>('');
  const pending = useRef<Destination | ''>('');
  const owner = useRef(props);
  owner.current = props;
  const { width, height } = useWindowDimensions();
  const wide = width > height;
  const lightState = ready && visible && !inactive && !destination ? torch.state : 'HIDDEN';
  const lit = torch.state === 'ON';
  const switching = torch.state === 'PENDING';
  const failed = torch.state === 'ERROR';
  const locked = switching || stage === 'PROCESSING';
  const [icon, hintKey, color] = hints[stage];
  const label = t(hintKey);
  const permission = stage === 'PERMISSION';
  const message = permission || stage.endsWith('_ERROR');
  function leave(next: Destination) {
    if (!visible || pending.current) return;
    if (!ready) {
      props[next]();
      return;
    }
    pending.current = next;
    transition(next);
  }
  function reset() {
    pending.current = '';
    transition('');
  }
  useEffect(() => {
    if (!visible) return;
    const back = BackHandler.addEventListener('hardwareBackPress', () => {
      leave('close');
      return true;
    });
    return () => back.remove();
  });
  useEffect(() => {
    let live = true;
    const granted = PermissionsAndroid.PERMISSIONS.CAMERA;
    PermissionsAndroid.request(granted).then((answer) => {
      if (!live) return;
      if (answer === 'granted') setReady(true);
      else hint('PERMISSION');
    });
    const state = AppState.addEventListener('change', (value) => {
      if (value !== 'active') suspend(true);
      else
        PermissionsAndroid.check(granted).then((ok) => {
          if (!live) return;
          if (!ok) hint('PERMISSION');
          setReady(ok);
          suspend(false);
        });
    });
    const updates = DeviceEventEmitter.addListener('buddyHint', (next: Stage) => {
      if (next === 'SHOT_ERROR' || next === 'CAMERA_ERROR') reset();
      hint(next);
    });
    const light = DeviceEventEmitter.addListener('buddyTorch', (value: Torch) => setTorch(value));
    const paused = DeviceEventEmitter.addListener('buddyPaused', (next: Destination) => {
      if (next !== pending.current || !owner.current.visible) return;
      owner.current[next]();
      reset();
    });
    const capture = DeviceEventEmitter.addListener(
      'buddyShot',
      async ({ name, outline }: { name: string; outline: number[] }) => {
        try {
          const pages = JSON.parse(await native.prepareScan(name, outline));
          await owner.current.save(name, pages);
          if (!live) return;
          justSaved(name);
          setReceipt('ok:' + name);
          Vibration.vibrate(65);
        } catch (error) {
          if (!live) return;
          reset();
          setReceipt('error:' + name);
          hint(
            error instanceof Error && error.message === 'Не видны края бумаги'
              ? 'PREPARE_ERROR'
              : 'SAVE_ERROR',
          );
        }
      },
    );
    return () => {
      live = false;
      state.remove();
      updates.remove();
      light.remove();
      paused.remove();
      capture.remove();
    };
  }, []);

  // The same native scanner survives review and photo import. It acknowledges a
  // transition only after CameraX is unbound and a pending shot is committed.
  return (
    <View
      pointerEvents={visible ? 'auto' : 'none'}
      importantForAccessibility={visible ? 'auto' : 'no-hide-descendants'}
      style={[StyleSheet.absoluteFill, { backgroundColor: '#050706', opacity: visible ? 1 : 0 }]}
    >
      {ready && (
        <Camera
          style={StyleSheet.absoluteFill}
          front={front}
          ref={camera}
          receipt={receipt}
          pause={!visible ? 'hidden' : destination || (inactive ? 'hidden' : '')}
          discarded={lastSource && props.discarded(lastSource) ? lastSource : ''}
        />
      )}
      <View
        style={{
          flexDirection: 'row',
          alignItems: 'flex-start',
          marginTop: 10,
          marginHorizontal: 12,
          gap: 6,
        }}
      >
        {lightState !== 'HIDDEN' ? (
          <Pressable
            testID="scan-torch"
            accessibilityRole="button"
            accessibilityState={{ disabled: locked, busy: switching }}
            accessibilityLabel={t(torchActions[lightState])}
            disabled={locked}
            onPress={() =>
              UIManager.dispatchViewManagerCommand(findNodeHandle(camera.current), 'torch', [torch.version])
            }
            style={({ pressed }) => ({
              width: 82,
              height: 48,
              borderRadius: 24,
              flexDirection: 'row',
              alignItems: 'center',
              justifyContent: 'center',
              gap: 4,
              opacity: pressed ? 0.66 : 1,
              backgroundColor: lit ? '#ffdc82' : failed ? warning : neutral,
            })}
          >
            <Icon name="bolt" color={lit ? '#17241e' : 'white'} />
            <Text
              maxFontSizeMultiplier={1.3}
              style={{ color: lit ? '#17241e' : 'white', fontSize: 14, fontWeight: '700' }}
            >
              {switching ? '…' : failed ? '!' : torch.state}
            </Text>
          </Pressable>
        ) : (
          !wide && <View style={{ width: 48 }} />
        )}
        <View style={{ flex: 1, alignItems: wide ? 'flex-start' : 'center' }}>
          <Pressable
            disabled={!permission}
            onPress={() => void Linking.openSettings()}
            accessible
            accessibilityRole={permission ? 'button' : 'image'}
            accessibilityLiveRegion="polite"
            accessibilityLabel={label}
            testID={'hint-' + stage}
            style={{
              backgroundColor: color,
              borderRadius: 24,
              minHeight: 48,
              minWidth: 48,
              paddingHorizontal: 11,
              alignItems: 'center',
              justifyContent: 'center',
              flexDirection: 'row',
              gap: 7,
            }}
          >
            <Icon name={icon} color="white" size={26} />
            {message && (
              <Text style={{ color: 'white', fontSize: 14, flexShrink: 1, paddingVertical: 7 }}>{label}</Text>
            )}
          </Pressable>
        </View>
        <View
          style={{ width: lightState !== 'HIDDEN' && !message && !wide ? 82 : 48, alignItems: 'flex-end' }}
        >
          <View style={{ backgroundColor: neutral, borderRadius: 25 }}>
            <IconButton
              name="close"
              id="scan-close"
              label={t('Закрыть камеру')}
              light
              on={() => leave('close')}
            />
          </View>
        </View>
      </View>
      <View style={{ position: 'absolute', left: 12, bottom: 12 }}>
        <Pressable
          testID="scan-preview"
          accessibilityRole="button"
          accessibilityLabel={t('Просмотреть сканы')}
          onPress={() => leave('quick')}
          style={({ pressed }) => ({
            opacity: pressed ? 0.66 : 1,
            width: 54,
            height: 62,
            borderColor: '#ffffff57',
            borderWidth: 1,
            borderRadius: 10,
            padding: 3,
            alignItems: 'center',
            justifyContent: 'center',
            backgroundColor: neutral,
          })}
        >
          {latest ? (
            <View style={{ width: '100%', height: '100%' }}>
              <Picture name={latest.image} turns={latest.turns} />
            </View>
          ) : (
            <Icon name="stack" color="white" />
          )}
        </Pressable>
      </View>
      <View
        style={{
          position: 'absolute',
          alignSelf: 'center',
          bottom: 16,
          backgroundColor: neutral,
          borderRadius: 24,
        }}
      >
        <IconButton
          name="import"
          label={t('Импортировать фото')}
          light
          disabled={!!destination}
          on={() => leave('importFile')}
        />
      </View>
      <View
        style={{ position: 'absolute', right: 12, bottom: 16, backgroundColor: neutral, borderRadius: 24 }}
      >
        <IconButton
          name="switch"
          id="scan-switch"
          label={t('Сменить камеру')}
          light
          disabled={!ready || stage === 'PROCESSING' || !!destination}
          on={() => {
            hint('START');
            setFront(!front);
          }}
        />
      </View>
    </View>
  );
}
