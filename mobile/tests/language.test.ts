import test from 'node:test';
import assert from 'node:assert/strict';
import { defaults, instructions } from '../src/archive';
import { explanation } from '../src/issues';
import { errorMessage, setLanguage, t } from '../src/language';

test('language changes UI and diagnostics without changing recognition input', () => {
  const input = instructions(defaults);
  assert.equal(t('Настройки'), 'Настройки');
  setLanguage('en');
  try {
    assert.equal(t('Настройки'), 'Settings');
    assert.equal(t('Включить подсветку'), 'Turn on torch');
    assert.equal(t('Выключить подсветку'), 'Turn off torch');
    assert.equal(explanation().title, 'Partial response');
    assert.equal(errorMessage('Не видны края бумаги'), 'Paper edges not visible');
    assert.deepEqual(instructions(defaults), input);
  } finally {
    setLanguage('ru');
  }
  assert.equal(explanation().title, 'Неполный ответ');
});
