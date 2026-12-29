import test from 'node:test';
import assert from 'node:assert/strict';
import { readAnswer, InvalidAnswer } from '../src/archive';
import { explanation } from '../src/issues';
import type { Job, Diagnostic } from '../src/session';

test('acknowledgments distinguish a blank sheet, no text, invalid output, refusal and truncation', () => {
  const parse = (data: object) => readAnswer(JSON.stringify({ status: 'completed', ...data }), 'gpt-6-luna');
  const output = (text: string) => [{ type: 'message', content: [{ type: 'output_text', text }] }];
  for (const [issue, data] of [
    ['REFUSAL', { output: [{ type: 'message', content: [{ type: 'refusal', refusal: 'PRIVATE' }] }] }],
    ['FORMAT', { output: true }],
    ['EMPTY', { output: [] }],
    ['EMPTY', { output: output('NAB|?|page\n') }],
    ['EMPTY', { output: output('NAB|?|page\n\u00a0\u202f\ufeff\u2028 \u2029') }],
  ] as const) {
    assert.throws(
      () => parse(data),
      (e) => e instanceof InvalidAnswer && e.kind === issue,
    );
  }
  assert.equal(parse({ output: output('NAB|?|page\n<empty>') }).answer.text, '');
  for (const [reason, kind] of [
    ['max_output_tokens', 'LENGTH'],
    ['content_filter', 'FILTERED'],
    ['PRIVATE', 'PARTIAL'],
  ]) {
    const empty = parse({ status: 'incomplete', incomplete_details: { reason }, output: [] });
    assert.equal(empty.outcome, kind);
    assert.equal(empty.answer.partial, true);
    assert.equal(empty.answer.text, '');
    assert.doesNotMatch(JSON.stringify(empty), /PRIVATE/);
  }
});

test('explanations use only verified fields from this attempt, including legacy jobs', () => {
  const old: Job = {
    page: 'PRIVATE_PAGE',
    attempt: 'PRIVATE_ATTEMPT',
    model: 'gpt-6-luna',
    image: 'PRIVATE_IMAGE',
    version: 'PRIVATE_VERSION',
    state: 'error',
    message: 'Нет подтверждения ответа',
  };
  assert.equal(explanation(undefined, old).details, 'Причина · неизвестна\nМодель · gpt-6-luna');
  assert.equal(explanation(undefined, old).charge, true);
  assert.equal(explanation(undefined, { ...old, message: 'Проверь ключ в настройках' }).settings, true);
  assert.equal(explanation(undefined, undefined, 'PRIVATE_MODEL').details, 'Причина · Неполный ответ');
  const d: Diagnostic = {
    ...old,
    kind: 'RATE',
    http: 429,
    code: 'rate_limit_exceeded',
    started: 1700000000123,
  };
  const info = explanation(d, old);
  assert.match(info.details, /Время · \d\d\.\d\d\.\d{4} \d\d:\d\d:\d\d/);
  assert.match(info.details, /HTTP · 429\nКод · rate_limit_exceeded$/);
  assert.doesNotMatch(JSON.stringify(info), /PRIVATE/);
  for (const kind of ['PRIVATE', 'constructor', '__proto__', 'toString']) {
    const hostile = { ...d, code: 'PRIVATE_KEY', kind, model: 'PRIVATE_PROMPT', started: -1, http: 9999 };
    assert.equal(explanation(hostile, { ...old, message: 'PRIVATE_BODY' }).details, 'Причина · неизвестна');
  }
});
