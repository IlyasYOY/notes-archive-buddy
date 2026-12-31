import { t, errorMessage } from './language';
import { useEffect, useMemo, useState } from 'react';
import {
  Alert,
  AppState,
  DeviceEventEmitter,
  PermissionsAndroid,
  Platform,
  ToastAndroid,
} from 'react-native';
import { empty, retention, view } from './archive';
import { idle, Session, statusFor } from './session';
import { explanation } from './issues';
import { native } from './ui';

export const fail = (e: unknown) =>
  Alert.alert(
    t('Не удалось завершить'),
    e instanceof Error ? errorMessage(e.message) : t('Попробуй ещё раз'),
  );
export function useArchive() {
  const [{ doc, queue }, render] = useState({ doc: empty(), queue: idle });
  const [session] = useState(() => new Session(native, (doc, queue) => render({ doc, queue })));
  const [key, setKey] = useState(false);
  const [ready, setReady] = useState(false);
  const [problem, problemChanged] = useState(false);
  const state = useMemo(() => view(doc), [doc]);
  const jobs = useMemo(() => new Map(queue.jobs.map((j) => [j.version, j])), [queue]);
  function status(id: string) {
    const p = state.page(id);
    return statusFor(p, jobs.get(p.version));
  }
  const diagnoses = useMemo(() => {
    const list = queue.diagnostics ?? [];
    return new Map(list.map((d) => [d.attempt, d]));
  }, [queue]);
  const partials = useMemo(
    () => new Map((queue.diagnostics ?? []).filter((d) => d.reply).map((d) => [d.reply, d])),
    [queue],
  );
  function problemFor(id: string) {
    const page = state.page(id);
    if (!page) return;
    const job = jobs.get(page.version);
    const current = statusFor(page, job);
    if (current !== 'error' && current !== 'partial') return;
    const diagnostic = job
      ? diagnoses.get(job.attempt)
      : partials.get(state.heads.get(id + '.answer')?.[0]?.id);
    return explanation(
      diagnostic?.page === id && diagnostic.version === page.version ? diagnostic : undefined,
      job,
      page.answer?.model,
      !!page.answer?.text,
    );
  }
  async function open() {
    problemChanged(false);
    try {
      const recoveryWarning = await session.open();
      setKey(await native.hasKey());
      setReady(true);
      if (recoveryWarning)
        ToastAndroid.show(
          t('Не удалось восстановить некоторые снимки. Повторим при следующем запуске.'),
          ToastAndroid.LONG,
        );
    } catch (e) {
      problemChanged(true);
      fail(e);
    }
  }
  useEffect(() => {
    void open();
  }, []);
  useEffect(() => {
    if (!ready) return;
    const event = DeviceEventEmitter.addListener('buddyArchive', () => session.refresh().catch(fail));
    const foreground = AppState.addEventListener('change', (s) => {
      if (s === 'active') session.refresh(true).catch(fail);
    });
    session.refresh().catch(fail);
    return () => {
      event.remove();
      foreground.remove();
    };
  }, [ready, session]);
  useEffect(() => {
    if (doc.manualTrash) return;
    const pageTime = state.ids.reduce(
      (date, k) => Math.min(date, state.page(k).trashedAt || Infinity),
      Infinity,
    );
    const at = state.trashedBooks.reduce((date, id) => Math.min(date, state.book(id).trashedAt!), pageTime);
    if (!Number.isFinite(at)) return;
    // Thirty days is longer than a signed 32-bit timer. Always reschedule
    // the remaining interval, even if no edits arrive in the meantime.
    let timer: ReturnType<typeof setTimeout>;
    const check = () => {
      const remaining = at + retention - Date.now();
      if (remaining <= 0) {
        session.refresh(true).catch(fail);
        return;
      }
      timer = setTimeout(check, Math.max(10, Math.min(2147483000, remaining)));
    };
    check();
    return () => clearTimeout(timer);
  }, [state, session, doc.manualTrash]);
  async function recognize(ids: string[], settings: () => void, retry = false) {
    if (!key) {
      Alert.alert(t('Добавь ключ OpenAI'), t('Сохрани ключ в настройках приложения.'), [
        { text: t('Закрыть') },
        { text: t('Настройки'), onPress: settings },
      ]);
      return;
    }
    try {
      const count = await session.request(doc, ids, retry, queue);
      if (
        count &&
        Platform.OS === 'android' &&
        Number(Platform.Version) >= 33 &&
        (await native.askNotifications())
      )
        await PermissionsAndroid.request(PermissionsAndroid.PERMISSIONS.POST_NOTIFICATIONS);
    } catch (e) {
      fail(e);
    }
  }
  return { state, doc, queue, session, key, setKey, ready, problem, open, status, problemFor, recognize };
}
