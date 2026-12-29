import { t } from './language';
import { useEffect, useState } from 'react';
import { Animated, Clipboard, Modal, ScrollView, Text, View, StyleSheet } from 'react-native';
import { Flight, useExpand } from './useExpand';
import { Frame, Page, Historic, numberOf } from './archive';
import { Sheet, State, SheetHandler, Source, ViewerDetails } from './Deck';
import { IconButton } from './Icon';
import { Header, Body, Field, Picture, styles as s, paper, ink, native } from './ui';
import { IssueCard } from './IssuePanel';
import type { Explanation } from './issues';
export type Mode = 'scan' | 'original' | 'text';
type ViewerProps = Source & {
  flight: Flight;
  id: string;
  page: Page;
  frame: Frame;
  state: State;
  issue?: Explanation;
  cover: boolean;
  mode: Mode;
  setMode: (mode: Mode) => void;
  act: SheetHandler;
  back: () => void;
  move: () => void;
  rotate: () => void;
  recognize: () => void;
  settings: () => void;
  history?: () => void;
  number: (n: string) => void;
  changeCover: () => void;
  restore: () => void;
  busy: boolean;
  save: (name: string, original: boolean) => void;
  copy: () => void;
};
export function Viewer({
  flight,
  id,
  page,
  frame,
  state,
  issue,
  ids,
  get,
  status,
  cover,
  mode,
  setMode,
  act,
  back,
  move,
  rotate,
  recognize,
  settings,
  history,
  number,
  changeCover,
  restore,
  busy,
  save,
  copy,
}: ViewerProps) {
  const [manual, setManual] = useState<string | null>(null);
  const motion = useExpand(flight);
  const current = mode === 'original' ? (frame.preview ?? frame.original) : page.image;
  // A display preview can differ from the immutable original sent to the picker.
  const source = mode === 'text' ? '' : mode === 'original' ? frame.original : page.image;
  const [available, setAvailable] = useState('');
  useEffect(() => {
    setAvailable('');
    if (!source || busy) return;
    let live = true;
    native.imageFormat(source).then(
      () => live && setAvailable(source),
      () => live && setAvailable(''),
    );
    return () => {
      live = false;
    };
  }, [source, busy]);
  const text = page.answer?.text;
  const canExport = mode === 'text' ? !!text?.trim() : !!source && available === source;
  function exportCurrent() {
    if (busy || !canExport || flight.closing) return;
    if (mode !== 'text') return save(source, mode === 'original');
    if (text) {
      Clipboard.setString(text);
      copy();
    }
  }
  const n = numberOf(page);
  const active = state === 'sending' || state === 'waiting';
  return (
    <View style={StyleSheet.absoluteFill} pointerEvents={flight.closing ? 'none' : 'auto'} testID="viewer">
      <Animated.View
        style={[StyleSheet.absoluteFill, { backgroundColor: paper, opacity: motion.progress }]}
      />
      <Animated.View style={[s.between, { paddingHorizontal: 6, gap: 0, opacity: motion.progress }]}>
        <IconButton name="back" label={t('Назад')} on={back} />
        <IconButton
          name="blank"
          id="mode-scan"
          label={t('Скан листа')}
          on={() => setMode('scan')}
          active={mode === 'scan'}
        />
        <IconButton
          name="original"
          id="mode-original"
          label={t('Оригинал')}
          on={() => setMode('original')}
          active={mode === 'original'}
        />
        <IconButton
          name="text"
          id="mode-text"
          label={t('Текст')}
          on={() => setMode('text')}
          active={mode === 'text'}
        />
        <IconButton
          id="viewer-export"
          name={mode === 'text' ? 'copy' : 'import'}
          label={
            mode === 'text'
              ? t('Копировать распознанный текст')
              : mode === 'original'
                ? t('Сохранить оригинал')
                : t('Сохранить скан')
          }
          disabled={busy || !canExport}
          on={exportCurrent}
        />
        {page.trash ? (
          <IconButton name="restore" label={t('Восстановить')} on={restore} />
        ) : mode === 'text' && issue ? (
          <View style={{ width: 48 }} />
        ) : (
          <IconButton
            name="send"
            label={state === 'error' || page.answer ? t('Повторить распознавание') : t('Распознать')}
            on={recognize}
            disabled={active || state === 'done'}
          />
        )}
      </Animated.View>
      <View
        ref={motion.area}
        collapsable={false}
        style={{ flex: 1 }}
        onLayout={({ nativeEvent: { layout } }) => motion.layout(layout.width, layout.height)}
      >
        <Animated.View
          style={[
            StyleSheet.absoluteFill,
            mode === 'text' ? { opacity: motion.progress } : motion.imageStyle,
          ]}
        >
          {mode === 'text' ? (
            <ScrollView
              style={{ flex: 1 }}
              contentContainerStyle={{ padding: 14, gap: 12 }}
              testID="raw-markdown"
            >
              {issue && (
                <IssueCard
                  issue={issue}
                  partial={state === 'partial'}
                  settings={settings}
                  retry={page.trash ? undefined : recognize}
                />
              )}
              {active && page.answer?.partial && (
                <Text style={s.sub}>{t('Идёт обработка. Показан предыдущий текст.')}</Text>
              )}
              <Text
                selectable
                style={{ color: ink, fontSize: 16, fontFamily: 'monospace', lineHeight: 24 }}
              >
                {page.answer
                  ? page.answer.text || (issue ? '' : t('Текста нет'))
                  : active
                    ? t('Распознаётся…')
                    : state === 'error'
                      ? ''
                      : t('Лист ещё не распознан')}
              </Text>
            </ScrollView>
          ) : (
            <Sheet
              full
              covered={!!flight.closing}
              ready={motion.ready}
              page={{ ...page, image: current, turns: mode === 'original' ? 0 : page.turns }}
              state={state}
              id={id}
              ids={ids}
              get={get}
              status={status}
              locked={page.trash}
              cover={cover}
              act={(k, image, event) => {
                if (image !== current || event === 'open') return;
                if (event === 'toggle') setMode(mode === 'original' ? 'scan' : 'original');
                else if (event === 'assign') {
                  if (!page.trash) page.book ? setManual(n) : move();
                } else act(k, page.image, event);
              }}
            />
          )}
        </Animated.View>
        {mode !== 'text' && (
          <Animated.View
            pointerEvents="box-none"
            style={[StyleSheet.absoluteFill, { opacity: motion.progress }]}
          >
            <ViewerDetails
              id={id}
              page={page}
              state={state}
              cover={cover}
              explain={() => act(id, page.image, 'issue')}
            />
          </Animated.View>
        )}
      </View>
      <Animated.View style={[s.between, { paddingHorizontal: 6, gap: 0, opacity: motion.progress }]}>
        {!page.trash && (
          <>
            <IconButton
              name="rotate"
              label={t('Повернуть скан против часовой стрелки')}
              disabled={mode !== 'scan'}
              on={rotate}
            />
            <IconButton
              name="number"
              label={n ? t('Изменить номер') : t('Указать номер')}
              on={() => setManual(n)}
            />
            <IconButton name="move" label={t('Перенести')} on={move} />
            {!!page.book && (
              <IconButton
                name="cover"
                label={cover ? t('Вернуть в тетрадь') : t('Сделать обложкой')}
                active={cover || !!page.answer?.cover}
                on={changeCover}
              />
            )}
          </>
        )}
        {history && <IconButton name="history" label={t('История')} on={history} />}
        {!page.trash && (
          <IconButton name="trash" label={t('В корзину')} danger on={() => act(id, page.image, 'trash')} />
        )}
      </Animated.View>
      {manual !== null && (
        <Modal transparent animationType="fade" onRequestClose={() => setManual(null)}>
          <View style={{ flex: 1, justifyContent: 'center', padding: 22, backgroundColor: '#14272188' }}>
            <View style={[s.panel, { backgroundColor: paper }]}>
              <Field
                placeholder={t('Номер на бумаге')}
                numeric
                value={manual}
                change={(v) => setManual(v.replace(/\D/g, '').slice(0, 6))}
              />
              <View style={s.between}>
                <IconButton name="close" label={t('Отмена')} on={() => setManual(null)} />
                <IconButton
                  name="check"
                  primary
                  label={t('Сохранить номер')}
                  on={() => {
                    number(manual);
                    setManual(null);
                  }}
                />
              </View>
            </View>
          </View>
        </Modal>
      )}
    </View>
  );
}
export function History({ versions, back }: { versions: Historic[]; back: () => void }) {
  return (
    <>
      <Header title={t('История')} back={back} />
      <Body>
        {versions.map((entry, i) => (
          <View key={entry.id + '-' + i} style={s.panel}>
            {entry.image ? (
              <View style={{ height: 320 }}>
                <Picture name={entry.image} />
              </View>
            ) : (
              <Text style={s.sub}>{t('Версия изображения неизвестна')}</Text>
            )}
            {!!(entry.manual ?? entry.answer?.number) && (
              <Text style={s.sub}>{entry.manual ?? entry.answer?.number}</Text>
            )}
            {entry.answer && (
              <Text style={{ color: ink, fontFamily: 'monospace' }} selectable>
                {entry.answer.text || t('Текста нет')}
              </Text>
            )}
          </View>
        ))}
      </Body>
    </>
  );
}
