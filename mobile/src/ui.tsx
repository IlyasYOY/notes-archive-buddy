import { t } from './language';
import React from 'react';
import { Image, NativeModules, Pressable, StyleSheet, Text, TextInput, View, ScrollView } from 'react-native';
import { IconButton } from './Icon';

export const native = NativeModules.Archive;
export const green = '#116349',
  paper = '#faf9f4',
  ink = '#1c332b',
  muted = '#66746c',
  wash = '#e2eee3',
  sand = '#efeee6';
export const styles = StyleSheet.create({
  screen: { flex: 1, backgroundColor: paper },
  body: { paddingHorizontal: 18, paddingBottom: 36, gap: 16 },
  row: { flexDirection: 'row', alignItems: 'center', gap: 8, flexWrap: 'wrap' },
  between: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: 8 },
  title: { fontFamily: 'serif', color: ink, fontSize: 31, flex: 1, letterSpacing: -1 },
  heading: { fontSize: 19, fontWeight: '600', color: ink },
  sub: { color: muted, fontSize: 14, lineHeight: 20 },
  header: {
    paddingHorizontal: 18,
    paddingVertical: 8,
    flexDirection: 'row',
    alignItems: 'center',
    gap: 6,
  },
  grid: { flexDirection: 'row', flexWrap: 'wrap', columnGap: '4%', rowGap: 22 },
  button: {
    minHeight: 48,
    paddingHorizontal: 14,
    paddingVertical: 10,
    borderRadius: 14,
    alignItems: 'center',
    justifyContent: 'center',
  },
  field: {
    backgroundColor: '#fffefa',
    color: ink,
    borderColor: '#ced7cd',
    borderWidth: 1,
    borderRadius: 13,
    padding: 13,
    fontSize: 16,
    minHeight: 50,
  },
  panel: { padding: 16, borderRadius: 17, gap: 12, backgroundColor: sand },
  sheet: {
    borderRadius: 14,
    backgroundColor: sand,
    aspectRatio: 0.79,
    alignItems: 'center',
    justifyContent: 'center',
    overflow: 'hidden',
    padding: 9,
  },
  hero: { paddingVertical: 36, paddingHorizontal: 18, alignItems: 'center', gap: 13 },
  toast: {
    backgroundColor: ink,
    borderRadius: 15,
    paddingHorizontal: 16,
    paddingVertical: 9,
    flexDirection: 'row',
    alignItems: 'center',
    gap: 8,
    margin: 12,
  },
});
const s = styles;
export type Action = () => void;
export function Btn({
  label,
  on,
  primary = false,
  quiet = false,
  danger = false,
  disabled = false,
  inert = false,
  active = false,
  wide = false,
  testID,
}: {
  label: string;
  on: Action;
  primary?: boolean;
  quiet?: boolean;
  danger?: boolean;
  disabled?: boolean;
  inert?: boolean;
  active?: boolean;
  wide?: boolean;
  testID?: string;
}) {
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={label}
      testID={testID}
      accessible={!inert}
      focusable={!inert}
      disabled={disabled || inert}
      onPress={on}
      style={({ pressed }) => [
        s.button,
        {
          backgroundColor: primary ? green : active ? wash : quiet ? 'transparent' : sand,
          opacity: disabled ? 0.4 : pressed ? 0.64 : 1,
        },
        wide && { flex: 1 },
      ]}
    >
      <Text
        style={{
          fontSize: 15,
          fontWeight: '600',
          color: primary ? 'white' : danger ? '#983c2c' : green,
          textAlign: 'center',
        }}
      >
        {label}
      </Text>
    </Pressable>
  );
}
export function Field({
  testID,
  value,
  change,
  placeholder,
  multi = false,
  secure = false,
  numeric = false,
}: {
  testID?: string;
  value: string;
  change: (v: string) => void;
  placeholder: string;
  multi?: boolean;
  secure?: boolean;
  numeric?: boolean;
}) {
  return (
    <TextInput
      testID={testID}
      accessibilityLabel={placeholder}
      style={[s.field, multi && { minHeight: 96, textAlignVertical: 'top' }]}
      value={value}
      multiline={multi}
      secureTextEntry={secure}
      autoComplete="off"
      importantForAutofill="noExcludeDescendants"
      autoCorrect={false}
      autoCapitalize={secure ? 'none' : 'sentences'}
      keyboardType={numeric ? 'number-pad' : 'default'}
      placeholderTextColor={muted}
      placeholder={placeholder}
      onChangeText={change}
    />
  );
}
export function Header({
  title,
  back,
  inert,
  children,
}: {
  title: string;
  back?: Action;
  inert?: boolean;
  children?: React.ReactNode;
}) {
  const [width, setWidth] = React.useState(0);
  return (
    <View style={s.header}>
      {back && <IconButton name="back" label={t('Назад')} on={back} inert={inert} />}
      {/* Android keeps the fitted text size across resizes. Refit from the title style on each width. */}
      <Text
        key={width}
        onLayout={(event) => setWidth(event.nativeEvent.layout.width)}
        numberOfLines={1}
        adjustsFontSizeToFit
        minimumFontScale={0.68}
        style={s.title}
      >
        {title}
      </Text>
      {children}
    </View>
  );
}
export const Body = ({ children }: { children: React.ReactNode }) => (
  <ScrollView keyboardShouldPersistTaps="handled" contentContainerStyle={s.body}>
    {children}
  </ScrollView>
);
export const Row = ({ children }: { children: React.ReactNode }) => <View style={s.row}>{children}</View>;
export function Picture({
  name,
  turns = 0,
  full = false,
  loaded,
}: {
  name: string;
  turns?: number;
  full?: boolean;
  loaded?: (ratio: number) => void;
}) {
  // Rotate the viewport around its centre. An odd quarter-turn swaps the
  // available dimensions before fitting, so neither edge can be clipped.
  const odd = turns % 2 !== 0;
  const [box, set] = React.useState({ w: 0, h: 0 });
  const [ratio, read] = React.useState(0);
  const tick = React.useRef(loaded);
  tick.current = loaded;
  React.useEffect(() => {
    if (ratio) tick.current?.(odd ? 1 / ratio : ratio);
  }, [ratio, turns, odd]);
  return (
    <View
      style={{ width: '100%', height: '100%', alignItems: 'center', justifyContent: 'center' }}
      onLayout={({
        nativeEvent: {
          layout: { width: w, height: h },
        },
      }) => set((old) => (old.w === w && old.h === h ? old : { w, h }))}
    >
      <Image
        style={[
          odd ? { width: box.h, height: box.w } : { width: '100%', height: '100%' },
          { transform: [{ rotate: -90 * turns + 'deg' }] },
        ]}
        source={{ uri: native.root + name }}
        resizeMode="contain"
        fadeDuration={0}
        resizeMethod={full ? 'scale' : 'resize'}
        onLoad={
          loaded
            ? (e) => {
                const r = e.nativeEvent.source;
                if (r.height > 0) read(r.width / r.height);
              }
            : undefined
        }
      />
    </View>
  );
}
export function Empty({
  title,
  text,
  children,
}: {
  title: string;
  text: string;
  children?: React.ReactNode;
}) {
  return (
    <View style={s.hero}>
      <View
        style={{
          width: 86,
          height: 106,
          backgroundColor: '#d5e2d9',
          borderRadius: 6,
          transform: [{ rotate: '9deg' }],
          margin: 14,
        }}
      >
        <View
          style={{
            backgroundColor: '#fffef9',
            elevation: 3,
            borderRadius: 6,
            padding: 13,
            height: 106,
            gap: 9,
            transform: [{ rotate: '-14deg' }],
          }}
        >
          <View
            style={{ width: 33, height: 4, borderRadius: 2, backgroundColor: green, marginVertical: 4 }}
          />
          {[0, 1, 2, 3, 4].map((n) => (
            <View key={n} style={{ borderBottomColor: '#c5d4c8', borderBottomWidth: 1 }} />
          ))}
        </View>
      </View>
      <Text style={s.heading}>{title}</Text>
      {!!text && <Text style={[s.sub, { textAlign: 'center', maxWidth: 260 }]}>{text}</Text>}
      {children}
    </View>
  );
}
