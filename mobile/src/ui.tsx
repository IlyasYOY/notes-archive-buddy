import React from 'react';
import {
  Image,
  NativeModules,
  Pressable,
  StyleSheet,
  Text,
  TextInput,
  View,
  ScrollView,
} from 'react-native';
import { Page, numberOf, status, Book } from './archive';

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
    paddingVertical: 15,
    flexDirection: 'row',
    alignItems: 'center',
    gap: 6,
  },
  grid: { flexDirection: 'row', flexWrap: 'wrap', columnGap: '4%', rowGap: 22 },
  tile: { width: '48%', gap: 7 },
  button: {
    minHeight: 44,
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
  dock: {
    backgroundColor: '#f2f3eb',
    borderTopWidth: 1,
    borderColor: '#dfe3d9',
    padding: 10,
    gap: 6,
    flexDirection: 'row',
    justifyContent: 'space-around',
  },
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
  active?: boolean;
  wide?: boolean;
  testID?: string;
}) {
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={label}
      testID={testID}
      disabled={disabled}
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
  value,
  change,
  placeholder,
  multi = false,
  secure = false,
  numeric = false,
}: {
  value: string;
  change: (v: string) => void;
  placeholder: string;
  multi?: boolean;
  secure?: boolean;
  numeric?: boolean;
}) {
  return (
    <TextInput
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
  children,
}: {
  title: string;
  back?: Action;
  children?: React.ReactNode;
}) {
  return (
    <View style={s.header}>
      {back && (
        <Pressable accessibilityLabel="Назад" onPress={back} style={{ width: 38 }} hitSlop={8}>
          <Text style={{ fontSize: 30, color: green }}>‹</Text>
        </Pressable>
      )}
      <Text numberOfLines={2} style={s.title}>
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
export const Row = ({ children }: { children: React.ReactNode }) => (
  <View style={s.row}>{children}</View>
);
export function Picture({ name }: { name: string }) {
  return (
    <Image
      style={{ width: '100%', height: '100%' }}
      source={{ uri: native.root + name }}
      resizeMode="contain"
    />
  );
}
export function Sheets({
  ids,
  get,
  open,
  selected,
  choose,
}: {
  ids: string[];
  get: (id: string) => Page;
  open: (id: string) => void;
  selected?: string[];
  choose?: (id: string) => void;
}) {
  return (
    <View style={s.grid}>
      {ids.map((id) => {
        const p = get(id),
          chosen = selected?.includes(id),
          n = numberOf(p);
        return (
          <Pressable
            key={id}
            accessibilityRole="button"
            accessibilityLabel={(n ? 'Лист ' + n : 'Лист') + ', ' + status(p)}
            accessibilityState={{ selected: !!chosen }}
            onLongPress={choose ? () => choose(id) : undefined}
            onPress={() => open(id)}
            style={s.tile}
          >
            <View style={[s.sheet, { borderWidth: 2, borderColor: chosen ? green : 'transparent' }]}>
              <Picture name={p.image} />
              {selected && (
                <View
                  style={{
                    backgroundColor: chosen ? green : paper,
                    borderColor: green,
                    borderWidth: 1,
                    width: 26,
                    height: 26,
                    borderRadius: 13,
                    position: 'absolute',
                    top: 8,
                    right: 8,
                    alignItems: 'center',
                    justifyContent: 'center',
                  }}
                >
                  <Text style={{ color: 'white' }}> {chosen ? '✓ ' : ''}</Text>
                </View>
              )}
            </View>
            <View style={s.between}>
              <Text
                style={{
                  color: p.answer?.partial ? '#985218' : p.answer ? green : muted,
                  fontSize: 13,
                  fontWeight: '600',
                }}
              >
                {p.answer && !p.answer.partial ? '✓ ' : ''}
                {status(p)}
              </Text>
              {!!n && <Text style={{ color: ink }}>{n}</Text>}
            </View>
          </Pressable>
        );
      })}
    </View>
  );
}
export function Volume({
  book,
  cover,
  count,
  open,
}: {
  book: Book;
  cover?: string;
  count: number;
  open: Action;
}) {
  return (
    <Pressable style={s.tile} accessibilityRole="button" onPress={open} accessibilityLabel={book.name}>
      <View
        style={{
          backgroundColor: book.color,
          borderRadius: 12,
          borderTopLeftRadius: 4,
          borderBottomLeftRadius: 4,
          aspectRatio: 0.74,
          elevation: 3,
          overflow: 'hidden',
          alignItems: 'center',
          justifyContent: 'center',
        }}
      >
        {cover ? (
          <Image style={{ width: '100%', height: '100%' }} source={{ uri: native.root + cover }} />
        ) : (
          <>
            <View
              style={{
                position: 'absolute',
                left: 9,
                top: 0,
                bottom: 0,
                borderColor: '#ffffff40',
                borderRightWidth: 1,
                width: 4,
                backgroundColor: '#0002',
              }}
            />
            <View
              style={{
                position: 'absolute',
                right: 12,
                top: 0,
                bottom: 0,
                width: 6,
                backgroundColor: '#0003',
              }}
            />
            <View style={{ width: '68%', padding: 4, backgroundColor: '#f4edd6', marginBottom: '24%' }}>
              <Text
                numberOfLines={3}
                style={{
                  fontFamily: 'serif',
                  fontStyle: 'italic',
                  textAlign: 'center',
                  paddingVertical: 10,
                  color: ink,
                  borderWidth: 1,
                  borderColor: '#bfac86',
                }}
              >
                {book.name}
              </Text>
            </View>
          </>
        )}
      </View>
      <Text style={{ color: ink, fontWeight: '600', fontSize: 16 }} numberOfLines={2}>
        {book.name}
      </Text>
      <Text style={s.sub}>Листов · {count}</Text>
    </Pressable>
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
      <Text style={[s.sub, { textAlign: 'center', maxWidth: 260 }]}>{text}</Text>
      {children}
    </View>
  );
}
