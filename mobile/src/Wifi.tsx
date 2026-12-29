import { t, language, Message } from './language';
import { useCallback, useEffect, useRef, useState } from 'react';
import {
  AccessibilityInfo,
  ActivityIndicator,
  Animated,
  DeviceEventEmitter,
  Easing,
  Linking,
  requireNativeComponent,
  StyleSheet,
  useWindowDimensions,
  Alert,
  AppState,
  Modal,
  NativeModules,
  PermissionsAndroid,
  Pressable,
  Text,
  View,
  ViewProps,
} from 'react-native';
import type { Session } from './session';
import type { Archive } from './archive';
import { Btn, Header, Body, styles as s, green, wash } from './ui';
import { Icon } from './Icon';

type State = {
  paired: boolean;
  unlinking: boolean;
  transfers: number;
  last: number;
  phase: string;
  confirm: string;
};
const bridge = NativeModules.BuddyWifi;
const labels: Record<string, Message> = {
  wifi: 'Подключи телефон и Mac к одной сети Wi-Fi.',
  restricted: 'Android запретил подключение. Проверь доступ к локальной сети и настройки VPN.',
  waiting: 'Mac недоступен. Проверь Wi-Fi и VPN.',
  idle: 'Открой приложение на Mac.',
  connecting: 'Подключение…',
  sync: 'Синхронизация…',
  ok: 'Архив обновлён',
  full: 'Освободи место на устройствах.',
  trust: 'Не удалось проверить защищённое соединение с Mac.',
  failed: 'Обмен прервался. Попробуем снова.',
  pair: 'QR-код недействителен. Создай новый на Mac.',
  invite: 'Mac не подтвердил приглашение. Проверь, что QR-код ещё действует.',
  camera: 'Разреши доступ к камере для чтения QR-кода.',
};
const initial = {
  paired: false,
  unlinking: false,
  transfers: 0,
  last: 0,
  phase: 'idle',
  confirm: '',
};

export function useWifi(session: Session, doc: Archive, ready: boolean, paused: boolean) {
  const [state, set] = useState<State>(initial);
  const [shown, show] = useState(false);
  const [foreground, active] = useState(AppState.currentState === 'active');
  const running = useRef(false);
  const requested = useRef(false);
  const generation = useRef(0);
  const [scan, setScan] = useState(false);
  const [pulse, setPulse] = useState<'rotate' | 'check'>();
  const previous = useRef(initial);
  const rotationStarted = useRef(0);
  const enabled = ready && foreground;
  const update = useCallback(async () => {
    const value: State = await bridge.status();
    set((old) =>
      old.paired === value.paired &&
      old.unlinking === value.unlinking &&
      old.transfers === value.transfers &&
      old.last === value.last &&
      old.phase === value.phase &&
      old.confirm === value.confirm
        ? old
        : value,
    );
  }, []);
  const exchange = useCallback(
    async (force = false) => {
      if (!enabled || paused) return;
      if (running.current) {
        // An explicit refresh should not be swallowed by a lightweight poll.
        if (force) requested.current = true;
        return;
      }
      running.current = true;
      try {
        do {
          requested.current = false;
          const ticket = generation.current;
          const raw = await bridge.exchange(force);
          if (raw) {
            let revision = -2;
            try {
              const delta = JSON.parse(raw);
              const current = () => ticket === generation.current && AppState.currentState === 'active';
              if (current()) revision = await session.acceptWifi(delta.revision, delta, current);
            } finally {
              await bridge.finish(revision);
            }
          }
          force = true;
        } while (requested.current && AppState.currentState === 'active');
      } catch {
        set((old) => ({ ...old, phase: 'failed' }));
      } finally {
        running.current = false;
        await update();
      }
    },
    [enabled, paused, session, update],
  );
  useEffect(() => {
    const subscription = AppState.addEventListener('change', (name) => active(name === 'active'));
    const events = DeviceEventEmitter.addListener('buddyWifiStatus', update);
    return () => {
      subscription.remove();
      events.remove();
    };
  }, [update]);
  useEffect(() => {
    if (!enabled) return;
    void update();
    if (!shown && !state.paired) return;
    const timer = setInterval(update, shown ? 450 : 1200);
    return () => clearInterval(timer);
  }, [enabled, shown, state.paired, update]);
  useEffect(() => {
    if (!enabled || !state.paired || paused) return;
    const start = setTimeout(() => void exchange(), 350);
    const timer = setInterval(() => void exchange(), 6000);
    return () => {
      clearInterval(timer);
      clearTimeout(start);
    };
  }, [doc, enabled, state.paired, state.unlinking, paused, exchange]);
  useEffect(() => {
    const old = previous.current;
    previous.current = state;
    if (state.paired && !old.paired) {
      setScan(false);
      void session.refresh().catch(() => set((v) => ({ ...v, phase: 'failed' })));
    }
    if (old.paired && !state.paired) {
      show(false);
      setScan(false);
    }
    if (state.phase === 'sync' && old.phase !== 'sync') rotationStarted.current = Date.now();
    if (!state.paired || state.unlinking || state.phase !== 'ok') {
      setPulse(undefined);
      return;
    }
    if (old.transfers === state.transfers) return;
    // Even a fast local transfer should be visible before the check mark.
    const elapsed = old.phase === 'sync' ? Math.max(0, Date.now() - rotationStarted.current) : 0;
    const delay = Math.max(0, 650 - elapsed);
    setPulse(delay ? 'rotate' : 'check');
    const tick = setTimeout(() => setPulse('check'), delay);
    const stop = setTimeout(() => setPulse(undefined), delay + 1000);
    return () => {
      clearTimeout(tick);
      clearTimeout(stop);
    };
  }, [session, state.paired, state.unlinking, state.phase, state.transfers]);

  function unlink(local = false) {
    Alert.alert(
      local ? t('Забыть только здесь?') : t('Разорвать пару?'),
      local ? t('На Mac пару нужно будет удалить вручную.') : t('Оба архива сохранятся.'),
      [
        { text: t('Отмена'), style: 'cancel' },
        {
          text: local ? t('Забыть') : t('Разорвать'),
          style: 'destructive',
          onPress: async () => {
            generation.current++;
            requested.current = false;
            try {
              await bridge.unlink(local);
              await update();
            } catch {
              Alert.alert(t('Не удалось разорвать пару'));
            }
          },
        },
      ],
    );
  }
  function close() {
    if (!state.paired) void bridge.cancel();
    setScan(false);
    show(false);
  }
  async function open() {
    const status: State = await bridge.status();
    set(status);
    setScan(!status.paired);
    show(true);
  }
  return {
    state,
    shown,
    scan,
    foreground,
    pulse,
    open,
    close,
    unlink,
    refresh: () => exchange(true),
  };
}

export type Wifi = ReturnType<typeof useWifi>;
function WifiMark({ wifi }: { wifi: Wifi }) {
  const { phase, unlinking } = wifi.state;
  const moving = phase === 'sync' || wifi.pulse === 'rotate';
  const rotation = useRef(new Animated.Value(0)).current;
  const [reduced, reduce] = useState(true);
  useEffect(() => {
    void AccessibilityInfo.isReduceMotionEnabled().then(reduce);
    const sub = AccessibilityInfo.addEventListener('reduceMotionChanged', reduce);
    return () => sub.remove();
  }, []);
  useEffect(() => {
    if (!moving || reduced) return;
    const spin = Animated.loop(
      Animated.timing(rotation, {
        toValue: 1,
        duration: 1450,
        easing: Easing.linear,
        useNativeDriver: true,
        isInteraction: false,
      }),
    );
    spin.start();
    return () => {
      spin.stop();
      rotation.setValue(0);
    };
  }, [moving, reduced, rotation]);
  const error = ['full', 'failed', 'trust', 'restricted', 'wifi', 'waiting'].includes(phase);
  const symbol = unlinking ? 'waiting' : error ? 'error' : wifi.pulse === 'check' ? 'check' : 'switch';
  return (
    <View
      style={{
        width: 38,
        height: 38,
        borderRadius: 12,
        alignItems: 'center',
        justifyContent: 'center',
        backgroundColor: moving ? wash : 'transparent',
      }}
    >
      <Animated.View
        style={{
          transform: [
            {
              rotate: rotation.interpolate({
                inputRange: [0, 1],
                outputRange: ['0deg', '360deg'],
              }),
            },
          ],
        }}
      >
        <Icon name={symbol} color={error && !unlinking ? '#9b3f32' : green} />
      </Animated.View>
    </View>
  );
}

export function WifiBadge({ wifi, inert }: { wifi: Wifi; inert?: boolean }) {
  const { unlinking, phase, paired } = wifi.state;
  return (
    <Pressable
      testID="wifi-badge"
      accessible={!inert}
      focusable={!inert}
      disabled={inert}
      accessibilityRole="button"
      accessibilityLabel={t('Синхронизация')}
      accessibilityValue={{
        text: unlinking ? t('Ожидаем разрыва') : paired ? t(labels[phase] ?? labels.idle) : t('Связать с Mac'),
      }}
      onPress={wifi.open}
      style={{
        width: 48,
        height: 48,
        justifyContent: 'center',
        alignItems: 'center',
      }}
    >
      <WifiMark wifi={wifi} />
    </Pressable>
  );
}

const Preview = requireNativeComponent<ViewProps>('BuddyPairCamera');

function PairPreview({ foreground }: { foreground: boolean }) {
  const { width, height } = useWindowDimensions();
  const [status, setStatus] = useState<'request' | 'allowed' | 'denied' | 'error'>('request');
  const side = Math.max(140, Math.min(width - 40, height - 210, 440));
  useEffect(() => {
    let live = true;
    const permission = PermissionsAndroid.PERMISSIONS.CAMERA;
    const subscription = DeviceEventEmitter.addListener('buddyPairCameraError', () => setStatus('error'));
    async function request() {
      const granted = await PermissionsAndroid.check(permission);
      if (!live) return;
      const allowed =
        granted || (await PermissionsAndroid.request(permission)) === PermissionsAndroid.RESULTS.GRANTED;
      if (live) setStatus(allowed ? 'allowed' : 'denied');
    }
    void request().catch(() => {
      if (live) setStatus('error');
    });
    return () => {
      live = false;
      subscription.remove();
    };
  }, []);
  useEffect(() => {
    if (!foreground || status !== 'denied') return;
    let live = true;
    void PermissionsAndroid.check(PermissionsAndroid.PERMISSIONS.CAMERA).then((granted) => {
      if (granted && live) setStatus('allowed');
    });
    return () => {
      live = false;
    };
  }, [foreground, status]);
  if (status === 'denied' || status === 'error')
    return (
      <>
        <Text style={s.sub}>{status === 'denied' ? t(labels.camera) : t('Не удалось открыть камеру.')}</Text>
        <Btn testID="wifi-app-settings" label={t('Настройки приложения')} on={() => void Linking.openSettings()} />
      </>
    );
  if (!foreground || status !== 'allowed') return null;
  return (
    <>
      <View
        style={{
          width: side,
          height: side,
          overflow: 'hidden',
          borderRadius: 20,
          backgroundColor: '#1c2521',
        }}
      >
        <Preview testID="wifi-camera" style={StyleSheet.absoluteFill} />
        <View
          pointerEvents="none"
          style={{
            position: 'absolute',
            top: '10%',
            bottom: '10%',
            left: '10%',
            right: '10%',
          }}
        >
          {[0, 1, 2, 3].map((n) => (
            <View
              key={n}
              style={{
                position: 'absolute',
                width: '18%',
                height: '18%',
                borderColor: '#91efd0',
                ...(n < 2 ? { top: 0, borderTopWidth: 3 } : { bottom: 0, borderBottomWidth: 3 }),
                ...(n % 2 ? { right: 0, borderRightWidth: 3 } : { left: 0, borderLeftWidth: 3 }),
                borderTopLeftRadius: n === 0 ? 14 : 0,
                borderTopRightRadius: n === 1 ? 14 : 0,
                borderBottomLeftRadius: n === 2 ? 14 : 0,
                borderBottomRightRadius: n === 3 ? 14 : 0,
              }}
            />
          ))}
        </View>
      </View>
      <Text style={s.sub}>{t('Наведи на QR-код с Mac')}</Text>
    </>
  );
}

export function WifiPanel({ wifi }: { wifi: Wifi }) {
  if (!wifi.shown) return null;
  const { paired, unlinking, last, phase, confirm } = wifi.state;
  return (
    <Modal visible animationType="fade" onRequestClose={wifi.close}>
      <View style={s.screen}>
        <Header title={t('Синхронизация')} back={wifi.close} />
        {paired ? (
          <Body>
            <View style={s.panel}>
              <View style={s.row}>
                <WifiMark wifi={wifi} />
                <Text style={s.heading}>{unlinking ? t('Обмен остановлен') : 'Mac'}</Text>
              </View>
              <Text testID={'wifi-phase-' + phase} style={s.sub}>
                {unlinking ? t('Ждём Mac для разрыва пары') : t(labels[phase] ?? labels.idle)}
              </Text>
              {!!last && !unlinking && (
                <Text style={s.sub}>
                  {t('Последний обмен ·')}{' '}
                  {new Date(last).toLocaleString(language === 'en' ? 'en-US' : 'ru-RU')}
                </Text>
              )}
            </View>
            {unlinking ? (
              <Btn
                testID="wifi-forget"
                label={t('Забыть только здесь')}
                quiet
                danger
                on={() => wifi.unlink(true)}
              />
            ) : (
              <>
                <Btn
                  testID="wifi-refresh"
                  label={t('Обновить сейчас')}
                  primary
                  on={wifi.refresh}
                  disabled={phase === 'sync'}
                />
                <Btn testID="wifi-unlink" label={t('Разорвать пару')} quiet danger on={() => wifi.unlink()} />
              </>
            )}
          </Body>
        ) : (
          <View
            style={{
              flex: 1,
              alignItems: 'center',
              justifyContent: 'center',
              gap: 18,
              paddingHorizontal: 18,
              paddingBottom: 32,
            }}
          >
            {confirm ? (
              <>
                <Text
                  style={{
                    fontFamily: 'monospace',
                    fontSize: 30,
                    color: green,
                    letterSpacing: 3,
                  }}
                >
                  {confirm.slice(0, 4)} {confirm.slice(4)}
                </Text>
                <Text style={s.sub}>{t('Подтверди на Mac')}</Text>
              </>
            ) : phase === 'connecting' ? (
              <ActivityIndicator color={green} />
            ) : phase !== 'idle' ? (
              <>
                <Text style={s.sub}>{t(labels[phase] ?? labels.idle)}</Text>
                <Btn label={t('Повторить')} on={() => void bridge.cancel()} />
              </>
            ) : wifi.scan ? (
              <PairPreview foreground={wifi.foreground} />
            ) : null}
          </View>
        )}
      </View>
    </Modal>
  );
}
