import React, { useEffect, useRef, useState } from 'react';
import {
  AppState,
  DeviceEventEmitter,
  PermissionsAndroid,
  requireNativeComponent,
  Text,
  Vibration,
  View,
  ViewProps,
} from 'react-native';
import { Btn, Header, native, Picture, Row, styles as s, green } from './ui';

const Camera = requireNativeComponent<ViewProps & { front: boolean; receipt: string }>('BuddyScanner');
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
  const [hint, setHint] = useState('Включаю камеру…'),
    [last, setLast] = useState<string[]>([]);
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
      } else setHint('Разреши доступ к камере в настройках Android');
    });
    const state = AppState.addEventListener('change', (status) => {
      if (cameraStarted && status === 'background') {
        active = false;
        close();
      }
    });
    const hints = DeviceEventEmitter.addListener('buddyHint', setHint);
    const shot = DeviceEventEmitter.addListener('buddyShot', async (name: string) => {
      try {
        const pages = JSON.parse(await native.prepare(name, false, -1, -1, false));
        if (!active) return;
        await saveRef.current(name, pages);
        if (!active) return;
        setReceipt('ok:' + name);
        setLast(pages);
        setHint('Можно листать');
        Vibration.vibrate(65);
      } catch {
        if (active) {
          setReceipt('error:' + name);
          setHint('Кадр не сохранён. Проверь края и освещение');
        }
      }
    });
    return () => {
      active = false;
      state.remove();
      hints.remove();
      shot.remove();
    };
  }, []);
  return (
    <View style={s.screen}>
      <Header title="Скан">
        <Btn label="Готово" quiet on={close} />
      </Header>
      <View style={{ flex: 1, backgroundColor: '#14231d', justifyContent: 'center' }}>
        {ready && <Camera key={String(front)} style={{ flex: 1 }} front={front} receipt={receipt} />}
        <View
          style={{
            position: 'absolute',
            top: 22,
            alignSelf: 'center',
            backgroundColor: hint === 'Можно листать' ? green : '#0a1815d9',
            padding: 13,
            borderRadius: 20,
            maxWidth: '90%',
          }}
        >
          <Text style={{ color: 'white', textAlign: 'center', fontWeight: '600' }}>{hint}</Text>
        </View>
      </View>
      <View style={[s.between, { padding: 12 }]}>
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
          on={() => setFront(!front)}
          disabled={!ready || hint === 'Обрабатываю…'}
        />
        <Btn label="В стопку" primary on={stack} />
      </View>
    </View>
  );
}
