import { t } from './language';
import { useState } from 'react';
import {
  Clipboard,
  Modal,
  Platform,
  Pressable,
  ScrollView,
  StyleSheet,
  Text,
  ToastAndroid,
  View,
} from 'react-native';
import { Btn, green, ink, paper, styles as s, wash } from './ui';
import { Icon, IconButton } from './Icon';
import type { Explanation } from './issues';

type Props = {
  issue: Explanation;
  retry?: () => void;
  settings: () => void;
  close?: () => void;
  text?: string;
  partial: boolean;
};

function copy(value: string) {
  Clipboard.setString(value);
  if (Number(Platform.Version) < 33) ToastAndroid.show(t('Скопировано'), ToastAndroid.SHORT);
}

// The same copy and actions are available from the scan, a selection and the text tab.
export function IssueCard({ issue, retry, settings, close, text, partial }: Props) {
  const [expanded, expand] = useState(false);
  const [reading, read] = useState(false);
  return (
    <View
      testID="issue-card"
      style={[s.panel, close && { backgroundColor: paper, paddingHorizontal: 20, paddingBottom: 24 }]}
    >
      <View style={s.row}>
        <Icon name={partial ? 'partial' : 'error'} color={partial ? '#885303' : '#a52222'} />
        <Text accessibilityRole="header" style={[s.heading, { flex: 1 }]} testID="issue-title">
          {issue.title}
        </Text>
        {close && <IconButton id="issue-close" name="close" on={close} label={t('Закрыть объяснение')} />}
      </View>
      <Text style={{ color: ink, fontSize: 16, lineHeight: 22 }} testID="issue-message">
        {issue.body}
      </Text>
      {retry && issue.charge && <Text style={s.sub}>{t('Повторный запрос может быть платным.')}</Text>}
      <View style={[s.row, { gap: 12 }]}>
        <Pressable
          accessibilityRole="button"
          testID="issue-details"
          accessibilityState={{ expanded }}
          onPress={() => expand(!expanded)}
          style={{ minHeight: 48, justifyContent: 'center' }}
        >
          <Text style={{ fontSize: 15, color: green, fontWeight: '600' }}>
            {expanded ? t('Скрыть подробности') : t('Подробнее')}
          </Text>
        </Pressable>
        {!!text && (
          <Btn
            label={reading ? t('Скрыть текст') : t('Читать текст')}
            active={reading}
            on={() => read(!reading)}
            testID="issue-read"
          />
        )}
      </View>
      {expanded && (
        <View style={{ backgroundColor: wash, gap: 4, padding: 12, borderRadius: 12 }}>
          <Text testID="issue-fields" style={{ fontSize: 14, lineHeight: 21, color: ink }}>
            {issue.details}
          </Text>
          <Btn
            quiet
            label={t('Скопировать диагностику')}
            testID="issue-copy"
            on={() => copy(issue.details)}
          />
        </View>
      )}
      {reading && !!text && (
        <View style={{ gap: 6 }}>
          <Text
            selectable
            testID="issue-markdown"
            style={{ color: ink, lineHeight: 22, fontFamily: 'monospace' }}
          >
            {text}
          </Text>
          <IconButton name="copy" label={t('Скопировать Markdown')} on={() => copy(text)} />
        </View>
      )}
      {retry && (
        <View style={[s.row, { justifyContent: 'flex-end' }]}>
          {issue.settings && <Btn label={t('Настройки')} testID="issue-settings" primary on={settings} />}
          <Btn label={t('Повторить')} primary={!issue.settings} testID="issue-retry" on={retry} />
        </View>
      )}
    </View>
  );
}

export function IssuePanel(props: Props & { close: () => void }) {
  return (
    <Modal transparent animationType="fade" onRequestClose={props.close}>
      <View
        style={{ flex: 1, backgroundColor: '#14272166', justifyContent: 'flex-end', alignItems: 'center' }}
      >
        <Pressable accessible={false} style={StyleSheet.absoluteFill} onPress={props.close} />
        <View
          style={{
            maxHeight: '94%',
            backgroundColor: paper,
            borderTopLeftRadius: 24,
            borderTopRightRadius: 24,
            overflow: 'hidden',
            maxWidth: 560,
            width: '100%',
          }}
        >
          <ScrollView bounces={false} keyboardShouldPersistTaps="handled">
            <IssueCard {...props} />
          </ScrollView>
        </View>
      </View>
    </Modal>
  );
}
