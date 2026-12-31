import { t } from './language';
import { ComponentRef, useEffect, useRef, useState } from 'react';
import {
  AccessibilityInfo,
  Animated,
  AppState,
  Easing,
  ActivityIndicator,
  BackHandler,
  DeviceEventEmitter,
  findNodeHandle,
  Linking,
  PermissionsAndroid,
  Pressable,
  requireNativeComponent,
  StyleSheet,
  Switch,
  Text,
  UIManager,
  useWindowDimensions,
  Vibration,
  View,
  ViewProps,
} from 'react-native';
import { Icon, IconButton, IconName } from './Icon';
import { Btn, native, Picture, green, ink, muted, paper } from './ui';
import { CaptureFeedback, flightGeometry, Rect, sameRect } from './captureFeedback';

const Camera = requireNativeComponent<
  ViewProps & {
    front: boolean;
    automatic: boolean;
    receipt: string;
    pause: string;
    discarded: string;
  }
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
  CONFIRMING: ['focus', 'Проверяю неподвижность страницы', neutral],
  MANUAL_READY: ['bounds', 'Нажми, чтобы снять страницу', neutral],
  PROCESSING: ['waiting', 'Обрабатываю', neutral],
  CAPTURED: ['check', 'Снято. Можно листать', green],
  SAVED: ['check', 'Готово. Можно листать дальше', green],
  DUPLICATE: ['next', 'Уже снято. Можно листать дальше', green],
  CAMERA_ERROR: ['error', 'Камера недоступна. Смени камеру', warning],
  SHOT_ERROR: ['error', 'Не удалось снять. Держи телефон ровно', warning],
  PREPARE_ERROR: ['bounds', 'Покажи все углы листа', warning],
  SAVE_ERROR: ['error', 'Не удалось сохранить снимок', warning],
} as const satisfies Record<string, readonly [IconName, string, string]>;
type Stage = keyof typeof hints;
type Destination = 'close' | 'quick' | 'importFile';
type Review = { name: string; pages: string[]; full: boolean; earlyFeedback?: boolean };
type Capture = {
  name: string;
  outline?: number[];
  pages?: string[];
  manual?: boolean;
  earlyFeedback?: boolean;
};
type Props = {
  visible: boolean;
  latest?: { image: string; turns?: number };
  discarded: (filename: string) => boolean;
  save: (name: string, pages: string[], full?: boolean) => Promise<void>;
  close: () => void;
  quick: () => void;
  importFile: () => void;
};

type Flight = { name: string; preview: Rect; thumbnail: Rect };

// Keep the actual fsynced JPEG entirely separate from the durable archive
// thumbnail. If its image cannot be decoded promptly, the pending badge still
// tells the truth and there is no synthetic photo or late flash.
function CaptureFlight({ flight, done }: { flight: Flight; done: () => void }) {
  const [ratio, setRatio] = useState(0);
  const progress = useRef(new Animated.Value(0)).current;
  const callback = useRef(done);
  callback.current = done;
  const geometry = flightGeometry(flight.preview, flight.thumbnail, ratio);
  useEffect(() => {
    if (!geometry) {
      const timeout = setTimeout(() => callback.current(), 550);
      return () => clearTimeout(timeout);
    }
    const animation = Animated.sequence([
      Animated.timing(progress, {
        toValue: 0.17,
        duration: 70,
        easing: Easing.linear,
        useNativeDriver: true,
      }),
      Animated.timing(progress, {
        toValue: 1,
        duration: 350,
        easing: Easing.inOut(Easing.cubic),
        useNativeDriver: true,
      }),
    ]);
    animation.start(({ finished }) => {
      if (finished) callback.current();
    });
    return () => animation.stop();
  }, [ratio, progress]);
  const rect = geometry ?? flight.preview;
  const movement = [0, 0.17, 1];
  const transform = geometry
    ? [
        {
          translateX: progress.interpolate({
            inputRange: movement,
            outputRange: [0, 0, geometry.dx],
          }),
        },
        {
          translateY: progress.interpolate({
            inputRange: movement,
            outputRange: [0, 0, geometry.dy],
          }),
        },
        {
          scale: progress.interpolate({
            inputRange: movement,
            outputRange: [1, 1, geometry.scale],
          }),
        },
      ]
    : [];
  return (
    <Animated.View
      pointerEvents="none"
      importantForAccessibility="no-hide-descendants"
      testID="scan-capture-flight"
      style={{
        position: 'absolute',
        left: rect.x,
        top: rect.y,
        width: rect.width,
        height: rect.height,
        zIndex: 20,
        elevation: 20,
        overflow: 'hidden',
        backgroundColor: '#050706',
        transform,
        opacity: geometry ? progress.interpolate({ inputRange: [0, 0.86, 1], outputRange: [1, 1, 0] }) : 0,
      }}
    >
      <Picture name={flight.name} loaded={(value) => setRatio((old) => old || value)} />
      {geometry && (
        <Animated.View
          style={[
            StyleSheet.absoluteFill,
            {
              backgroundColor: 'white',
              opacity: progress.interpolate({ inputRange: [0, 0.12, 0.2, 1], outputRange: [0.24, 0, 0, 0] }),
            },
          ]}
        />
      )}
    </Animated.View>
  );
}

export function Scan(props: Props) {
  const { visible, latest } = props;
  const [ready, setReady] = useState(false);
  const [flight, setFlight] = useState<Flight | null>(null);
  const [pendingSave, setPendingSave] = useState('');
  const feedback = useRef(new CaptureFeedback()).current;
  const viewport = useRef<Rect | null>(null);
  const thumbnail = useRef<Rect | null>(null);
  const reducedMotion = useRef(true);
  const appActive = useRef(AppState.currentState == null || AppState.currentState === 'active');
  const [front, setFront] = useState(false);
  const [automatic, setAutomatic] = useState(true);
  const [review, showReview] = useState<Review | null>(null);
  const reviewing = useRef<Review | null>(null);
  const [original, showOriginal] = useState(false);
  const [saving, setSaving] = useState(false);
  const [spreadError, setSpreadError] = useState(false);
  const [discardError, setDiscardError] = useState(false);
  const savingReview = useRef(false);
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
  const processing = stage === 'PROCESSING' || stage === 'CAPTURED';
  const locked = switching || processing || !!review;
  const [icon, hintKey, color] = hints[stage];
  const label = t(hintKey);
  const permission = stage === 'PERMISSION';
  const shutterDisabled =
    !ready || locked || inactive || !!destination || stage === 'CAMERA_ERROR' || stage === 'START';
  function leave(next: Destination) {
    if (!visible || pending.current || reviewing.current) return;
    if (!ready) {
      props[next]();
      return;
    }
    pending.current = next;
    transition(next);
    setFlight(null);
  }
  function reset() {
    pending.current = '';
    transition('');
  }
  function selectReview(next: Review | null) {
    if (reviewing.current?.name !== next?.name) {
      setSpreadError(false);
      setDiscardError(false);
    }
    reviewing.current = next;
    showReview(next);
    if (next) setFlight(null);
  }
  async function retry() {
    const current = reviewing.current;
    if (!current || savingReview.current) return;
    savingReview.current = true;
    setSaving(true);
    setDiscardError(false);
    try {
      // Acknowledge explicit discard only after its durable capture journal
      // has been removed. An interrupted discard cannot resurrect the image.
      await native.discardCapture(current.name);
      setReceipt('discard:' + current.name);
      selectReview(null);
      hint('SEARCH');
    } catch {
      setDiscardError(true);
    } finally {
      savingReview.current = false;
      setSaving(false);
    }
  }
  async function prepareSpread() {
    const current = reviewing.current;
    if (!current || current.pages.length || savingReview.current) return;
    savingReview.current = true;
    setSaving(true);
    setSpreadError(false);
    setDiscardError(false);
    try {
      const pages = JSON.parse(await native.prepareSpread(current.name));
      if (
        !Array.isArray(pages) ||
        pages.length !== 2 ||
        pages[0] === pages[1] ||
        !pages.every((page) => typeof page === 'string' && page.length > 0)
      ) {
        throw new Error('Invalid spread');
      }
      selectReview({ ...current, pages, full: false });
      showOriginal(false);
    } catch {
      // The original is untouched. An unavailable spread can be retried, or the
      // user can explicitly keep the original instead of guessing page bounds.
      setSpreadError(true);
    } finally {
      savingReview.current = false;
      setSaving(false);
    }
  }
  async function saveReview() {
    const current = reviewing.current;
    if (!current || savingReview.current) return;
    savingReview.current = true;
    setSaving(true);
    setSpreadError(false);
    setDiscardError(false);
    try {
      let prepared = current;
      if (!prepared.pages.length) {
        const pages = JSON.parse(await native.prepareSingleFull(prepared.name));
        prepared = { ...prepared, pages, full: true };
        selectReview(prepared);
      }
      await owner.current.save(prepared.name, prepared.pages, prepared.full);
      // A full original or a spread has no verified single-page identity.
      // Return to manual mode instead of silently recapturing the same scene.
      if (prepared.full || prepared.pages.length === 2) setAutomatic(false);
      justSaved(prepared.name);
      setReceipt('ok:' + prepared.name);
      selectReview(null);
      if (!prepared.earlyFeedback && owner.current.visible && appActive.current) Vibration.vibrate(65);
    } catch (error) {
      // Keep the staged source reviewable so a failed save can be retried.
      // The native camera is still waiting for a receipt for this exact filename.
      hint('SAVE_ERROR');
    } finally {
      savingReview.current = false;
      setSaving(false);
    }
  }
  useEffect(() => {
    setFlight(null);
  }, [visible, width, height]);
  useEffect(() => {
    let alive = true;
    let changed = false;
    const update = (value: boolean) => {
      if (!alive) return;
      reducedMotion.current = value;
      if (value) setFlight(null);
    };
    const listener = AccessibilityInfo.addEventListener('reduceMotionChanged', (value) => {
      changed = true;
      update(value);
    });
    AccessibilityInfo.isReduceMotionEnabled()
      .then((value) => {
        if (!changed) update(value);
      })
      .catch(() => {});
    return () => {
      alive = false;
      listener.remove();
    };
  }, []);
  useEffect(() => {
    if (!visible) return;
    const back = BackHandler.addEventListener('hardwareBackPress', () => {
      if (reviewing.current) void retry();
      else leave('close');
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
      appActive.current = value === 'active';
      if (value !== 'active') {
        setFlight(null);
        suspend(true);
      } else
        PermissionsAndroid.check(granted).then((ok) => {
          if (!live) return;
          if (!ok) hint('PERMISSION');
          setReady(ok);
          suspend(false);
        });
    });
    const updates = DeviceEventEmitter.addListener('buddyHint', (next: Stage) => {
      if (next === 'SHOT_ERROR' || next === 'CAMERA_ERROR') {
        reset();
        setPendingSave('');
        setFlight(null);
      }
      hint(next);
    });
    const light = DeviceEventEmitter.addListener('buddyTorch', (value: Torch) => setTorch(value));
    const paused = DeviceEventEmitter.addListener('buddyPaused', (next: Destination) => {
      if (next !== pending.current || !owner.current.visible) return;
      owner.current[next]();
      reset();
    });
    const early = DeviceEventEmitter.addListener('buddyFrameCaptured', ({ name }: { name: string }) => {
      if (!live || !feedback.early(name)) return;
      setPendingSave(name);
      // Haptic feedback is native, in the same callback that publishes this event.
      if (
        owner.current.visible &&
        appActive.current &&
        !pending.current &&
        !reviewing.current &&
        !reducedMotion.current &&
        viewport.current &&
        thumbnail.current
      ) {
        setFlight({ name, preview: viewport.current, thumbnail: thumbnail.current });
      }
    });
    const capture = DeviceEventEmitter.addListener(
      'buddyShot',
      async ({ name, outline, pages: prepared, manual, earlyFeedback }: Capture) => {
        const alreadyConfirmed = feedback.result(name, earlyFeedback);
        const clearPending = () => setPendingSave((old) => (old === name ? '' : old));
        if (prepared && (manual || !prepared.length)) {
          if (!live) return;
          reset();
          clearPending();
          showOriginal(!prepared.length);
          selectReview({ name, pages: prepared, full: false, earlyFeedback: alreadyConfirmed });
          return;
        }
        try {
          // The new single-page detector creates the PNG in native code.
          // Only legacy camera events contain an outline for prepareScan.
          const pages = prepared ?? JSON.parse(await native.prepareScan(name, outline));
          await owner.current.save(name, pages);
          if (!live) return;
          justSaved(name);
          setReceipt('ok:' + name);
          clearPending();
          if (!alreadyConfirmed && owner.current.visible && appActive.current) Vibration.vibrate(65);
        } catch (error) {
          if (!live) return;
          reset();
          clearPending();
          setFlight(null);
          if (prepared) {
            // Retain the native-prepared scan and offer another save attempt.
            // Review pauses the camera and torch until a matching receipt.
            showOriginal(!prepared.length);
            selectReview({ name, pages: prepared, full: false, earlyFeedback: alreadyConfirmed });
            hint('SAVE_ERROR');
          } else {
            setReceipt('error:' + name);
            hint(
              error instanceof Error && error.message === 'Не видны края бумаги'
                ? 'PREPARE_ERROR'
                : 'SAVE_ERROR',
            );
          }
        }
      },
    );
    return () => {
      live = false;
      state.remove();
      updates.remove();
      light.remove();
      paused.remove();
      early.remove();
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
      <View
        pointerEvents={review ? 'none' : 'auto'}
        importantForAccessibility={review ? 'no-hide-descendants' : 'auto'}
        style={StyleSheet.absoluteFill}
        onLayout={({ nativeEvent: { layout } }) => {
          if (!sameRect(viewport.current, layout)) setFlight(null);
          viewport.current = layout;
        }}
      >
        {ready && (
          <Camera
            style={StyleSheet.absoluteFill}
            front={front}
            automatic={automatic}
            ref={camera}
            receipt={receipt}
            pause={!visible || inactive ? 'hidden' : review ? 'review' : destination}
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
                style={{
                  color: lit ? '#17241e' : 'white',
                  fontSize: 14,
                  fontWeight: '700',
                }}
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
                maxWidth: '100%',
                paddingHorizontal: 11,
                alignItems: 'center',
                justifyContent: 'center',
                flexDirection: 'row',
                gap: 7,
              }}
            >
              <Icon name={icon} color="white" size={26} />
              <Text
                style={{
                  color: 'white',
                  fontSize: 13,
                  flexShrink: 1,
                  paddingVertical: 7,
                }}
              >
                {label}
              </Text>
            </Pressable>
          </View>
          <View style={{ width: 48, alignItems: 'flex-end' }}>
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
        {ready && !permission && (
          <View
            style={{
              alignSelf: 'center',
              marginTop: 8,
              flexDirection: 'row',
              alignItems: 'center',
              gap: 8,
              backgroundColor: neutral,
              borderRadius: 24,
              paddingLeft: 12,
              paddingRight: 5,
            }}
          >
            <Text style={{ color: 'white', fontWeight: '600', fontSize: 14 }}>{t('Автосъёмка')}</Text>
            <Switch
              testID="scan-auto"
              accessibilityLabel={t('Автосъёмка')}
              value={automatic}
              disabled={locked || !!destination || inactive}
              onValueChange={setAutomatic}
              trackColor={{ false: '#626d66', true: green }}
              thumbColor="white"
            />
          </View>
        )}
        <View
          style={{ position: 'absolute', left: 12, bottom: 12 }}
          onLayout={({ nativeEvent: { layout } }) => {
            if (!sameRect(thumbnail.current, layout)) setFlight(null);
            thumbnail.current = layout;
          }}
        >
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
            {!review && (!!pendingSave || stage === 'CAPTURED') && (
              <View
                testID="scan-pending-save"
                accessible
                accessibilityLabel={t('Сохраняю скан')}
                style={{
                  position: 'absolute',
                  right: -5,
                  top: -5,
                  width: 24,
                  height: 24,
                  borderRadius: 12,
                  backgroundColor: neutral,
                  borderColor: '#ffffff57',
                  borderWidth: 1,
                  alignItems: 'center',
                  justifyContent: 'center',
                }}
              >
                <ActivityIndicator size="small" color="white" />
              </View>
            )}
          </Pressable>
        </View>
        <View
          style={{
            position: 'absolute',
            left: 15,
            bottom: 84,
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
        <Pressable
          testID="scan-shutter"
          accessibilityRole="button"
          accessibilityLabel={t('Снять страницу')}
          accessibilityHint={t('Снимает и обрезает одну страницу локально, без распознавания текста.')}
          accessibilityState={{ disabled: shutterDisabled }}
          disabled={shutterDisabled}
          onPress={() => {
            const tag = findNodeHandle(camera.current);
            if (tag !== null) UIManager.dispatchViewManagerCommand(tag, 'capture', []);
          }}
          style={({ pressed }) => ({
            position: 'absolute',
            alignSelf: 'center',
            bottom: 12,
            alignItems: 'center',
            justifyContent: 'center',
            opacity: shutterDisabled ? 0.45 : pressed ? 0.66 : 1,
          })}
        >
          <View
            style={{
              width: 66,
              height: 66,
              borderRadius: 33,
              backgroundColor: green,
              borderWidth: 2,
              borderColor: '#fffefa',
              alignItems: 'center',
              justifyContent: 'center',
            }}
          >
            <Icon name="camera" color="white" size={29} />
          </View>
          <Text
            style={{
              color: 'white',
              fontWeight: '600',
              fontSize: 13,
              marginTop: 5,
              backgroundColor: neutral,
              borderRadius: 10,
              paddingHorizontal: 8,
              paddingVertical: 2,
            }}
          >
            {t('Снять страницу')}
          </Text>
        </Pressable>
        <View
          style={{
            position: 'absolute',
            right: 12,
            bottom: 16,
            backgroundColor: neutral,
            borderRadius: 24,
          }}
        >
          <IconButton
            name="switch"
            id="scan-switch"
            label={t('Сменить камеру')}
            light
            disabled={!ready || processing || !!destination}
            on={() => {
              hint('START');
              setFront(!front);
            }}
          />
        </View>
        {visible && !inactive && !destination && !review && flight && (
          <CaptureFlight
            key={flight.name}
            flight={flight}
            done={() => setFlight((old) => (old?.name === flight.name ? null : old))}
          />
        )}
      </View>
      {review && (
        <View
          testID="scan-review"
          style={[
            StyleSheet.absoluteFill,
            {
              backgroundColor: paper,
              paddingHorizontal: 12,
              paddingVertical: 12,
              gap: 8,
            },
          ]}
        >
          <Text
            style={{
              fontFamily: 'serif',
              fontSize: 24,
              color: ink,
              fontWeight: '600',
              textAlign: 'center',
            }}
          >
            {t('Проверка снимка')}
          </Text>
          {review.pages.length > 0 && !review.full && (
            <View style={{ flexDirection: 'row', gap: 8, justifyContent: 'center' }}>
              <Btn
                testID="scan-review-page"
                label={t('Скан')}
                active={!original}
                on={() => showOriginal(false)}
                disabled={saving}
              />
              <Btn
                testID="scan-review-original"
                label={t('Оригинал')}
                active={original}
                on={() => showOriginal(true)}
                disabled={saving}
              />
            </View>
          )}
          <View style={{ flex: 1 }}>
            {!original && review.pages.length === 2 ? (
              <View testID="scan-review-spread-pages" style={{ flex: 1, flexDirection: 'row', gap: 8 }}>
                {review.pages.map((page, index) => (
                  <View key={page} testID={'scan-review-spread-' + index} style={{ flex: 1 }}>
                    <Picture name={page} />
                  </View>
                ))}
              </View>
            ) : (
              <Picture name={original || !review.pages.length ? review.name : review.pages[0]} />
            )}
          </View>
          <Text
            accessibilityLiveRegion="polite"
            style={{
              textAlign: 'center',
              color:
                stage === 'SAVE_ERROR' ||
                spreadError ||
                discardError ||
                (review.earlyFeedback && !review.pages.length)
                  ? warning
                  : muted,
              fontSize: 14,
            }}
          >
            {discardError
              ? t('Не удалось отменить снимок. Повтори попытку.')
              : stage === 'SAVE_ERROR'
                ? t('Не удалось сохранить снимок')
                : spreadError
                  ? t('Не удалось определить разворот. Повтори попытку или сохрани оригинал.')
                  : review.pages.length === 2
                    ? t('Проверь границы обеих страниц перед сохранением.')
                    : review.pages.length && !review.full
                      ? t('Проверь границы страницы перед сохранением.')
                      : review.earlyFeedback && !review.pages.length
                        ? t('Не удалось подготовить скан. Можно переснять или сохранить оригинал.')
                        : t('Границы страницы не определены. Можно переснять или сохранить фото целиком.')}
          </Text>
          {saving && <ActivityIndicator color={green} />}
          {!review.pages.length && !saving && (
            <Btn testID="scan-review-spread" label={t('Разворот')} wide on={() => void prepareSpread()} />
          )}
          <View style={{ flexDirection: 'row', gap: 8 }}>
            <Btn
              testID="scan-review-retry"
              label={t('Повторить')}
              wide
              on={() => void retry()}
              disabled={saving}
            />
            <Btn
              testID="scan-review-save"
              label={review.pages.length && !review.full ? t('Сохранить') : t('Сохранить оригинал')}
              primary
              wide
              disabled={saving}
              on={() => void saveReview()}
            />
          </View>
        </View>
      )}
    </View>
  );
}
