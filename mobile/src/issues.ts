import { t } from './language';
import { models } from './archive';
import type { Diagnostic, Job } from './session';

const reasons = {
  KEY: ['Не удалось использовать ключ', 'Проверь ключ OpenAI в настройках.'],
  ACCESS: ['Доступ запрещён', 'Проверь права ключа и доступ к модели в проекте OpenAI.'],
  KEY_OR_ACCESS: [
    'Ключ или доступ',
    'Проверь ключ и разрешения в настройках. Точная причина не сохранилась.',
  ],
  MODEL: ['Модель недоступна', 'Проверь доступ к модели или выбери другую в настройках.'],
  RATE: ['Слишком много запросов', 'Подожди немного и повтори запрос.'],
  QUOTA: ['Исчерпан лимит API', 'Проверь баланс и лимит расходов в проекте OpenAI. Затем повтори запрос.'],
  LIMIT: [
    'Сработало ограничение API',
    'Тип ограничения неизвестен. Повтори позже или проверь лимиты проекта.',
  ],
  SERVICE: ['Сбой сервиса', 'Сервис не смог вернуть результат. Повтори позже.'],
  REJECTED: ['Запрос отклонён', 'Сервис не выполнил запрос. Проверь настройки распознавания.'],
  CONNECT: ['Нет соединения', 'Лист не отправлен. Проверь подключение и повтори запрос.'],
  TIMEOUT: ['Время ожидания истекло', 'Сервис не успел ответить. Проверь соединение и повтори позже.'],
  UNCONFIRMED: [
    'Нет подтверждения',
    'Неизвестно, завершилась ли обработка. Проверь соединение и повтори запрос.',
  ],
  IMAGE: ['Скан недоступен', 'Проверь, открывается ли изображение листа.'],
  SAVE: ['Ответ не сохранился', 'Проверь свободное место на устройстве и повтори запрос.'],
  FORMAT: ['Не удалось прочитать ответ', 'Ответ получен в неожиданном формате. Можно повторить запрос.'],
  REFUSAL: ['Модель отказалась отвечать', 'Проверь изображение и инструкцию для распознавания.'],
  EMPTY: ['Ответ без текста', 'Модель не вернула текст или отметку о пустом листе. Можно повторить запрос.'],
  PARTIAL: ['Неполный ответ', 'Обработка прервалась до завершения.'],
  LENGTH: [
    'Лимит длины ответа',
    'Сервис достиг лимита длины ответа. Попробуй сократить инструкцию или снизить уровень рассуждения.',
  ],
  FILTERED: ['Ответ ограничен', 'Сервис прервал ответ из-за фильтра содержимого.'],
  UNKNOWN: ['Не удалось подтвердить результат', 'Причина не сохранилась.'],
} as const;
type Reason = keyof typeof reasons;
const legacy = new Map<string, Reason>([
  ['Проверь ключ в настройках', 'KEY_OR_ACCESS'],
  ['Не удалось сохранить ответ', 'SAVE'],
  ['Ответ не удалось прочитать', 'FORMAT'],
]);
// Independent allowlist at the clipboard boundary, including imported model names.
const safeCodes = new Set([
  'invalid_api_key',
  'insufficient_permissions',
  'model_not_found',
  'rate_limit_exceeded',
  'rate_limit_error',
  'insufficient_quota',
  'billing_hard_limit_reached',
  'credit_balance_exhausted',
  'server_error',
  'invalid_request_error',
  'unsupported_value',
  'invalid_image',
  'invalid_image_format',
  'image_too_large',
  'context_length_exceeded',
  'content_filter',
  'max_output_tokens',
]);
export function explanation(diagnostic?: Diagnostic, failure?: Job, partialModel?: string, hasText = false) {
  const kind = diagnostic?.kind;
  const reason: Reason =
    kind && Object.prototype.hasOwnProperty.call(reasons, kind)
      ? (kind as Reason)
      : failure
        ? (legacy.get(failure.message) ?? 'UNKNOWN')
        : 'PARTIAL';
  const [title, body] = reasons[reason].map(t);
  const settings = ['KEY', 'ACCESS', 'KEY_OR_ACCESS', 'MODEL', 'REJECTED', 'LENGTH', 'REFUSAL'].includes(
    reason,
  );
  const partial = ['LENGTH', 'PARTIAL', 'FILTERED'].includes(reason);
  const model = diagnostic?.model ?? (failure ? failure.model : partialModel);
  const started = diagnostic?.started;
  const http = diagnostic?.http;
  const code = diagnostic?.code;
  const fields = [t('Причина · ') + (reason === 'UNKNOWN' ? t('неизвестна') : title)];
  if (started && Number.isSafeInteger(started) && started > 0 && started < 8640000000000000) {
    const date = new Date(started);
    const pad = (n: number) => String(n).padStart(2, '0');
    fields.push(
      t('Время · ') +
        [date.getDate(), date.getMonth() + 1, date.getFullYear()].map(pad).join('.') +
        ' ' +
        [date.getHours(), date.getMinutes(), date.getSeconds()].map(pad).join(':'),
    );
  }
  if (model && models.includes(model)) fields.push(t('Модель · ') + model);
  if (http && Number.isInteger(http) && http >= 100 && http <= 599) fields.push('HTTP · ' + http);
  if (code && safeCodes.has(code)) fields.push(t('Код · ') + code);
  const note = partial
    ? hasText
      ? t(' Часть текста сохранена.')
      : t(' Текст не получен.')
    : hasText
      ? t(' Сохранён текст предыдущей попытки.')
      : '';
  const charge = ![
    'CONNECT',
    'IMAGE',
    'KEY',
    'ACCESS',
    'MODEL',
    'RATE',
    'QUOTA',
    'LIMIT',
    'KEY_OR_ACCESS',
  ].includes(reason);
  return { title, body: body + note, settings, charge, details: fields.join('\n') };
}
export type Explanation = ReturnType<typeof explanation>;
