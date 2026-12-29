import { t } from './language';
import { useLayoutEffect, useMemo, useRef, useState } from 'react';
import { Animated, Easing, PanResponder, Pressable, StyleSheet, Text, View } from 'react-native';
import { sheetInsets } from './turn';
import type { Library, Page } from './archive';
import { Icon } from './Icon';
import { FIRST, LAST, RECENT, STACK, step, layers, Previews, SystemCover } from './shelf';
import type { Shelf } from './useShelf';
import { green, ink, Picture } from './ui';

const systemCovers = {
  [STACK]: { name: 'Стопка', color: '#836044', icon: 'stack', tint: '#e3c8a9' },
  [RECENT]: { name: 'Последние сканы', color: '#375770', icon: 'history', tint: '#b4ccd7' },
} as const;
// The whole press target stays still as portrait and landscape scans load.
// Only the front sheet needs to decode an image.
function PaperStack({
  scan,
  width,
  count,
  system,
}: {
  scan: Page;
  width: number;
  count: number;
  system: (typeof systemCovers)[SystemCover];
}) {
  const [ratio, loaded] = useState(0);
  const n = layers(count);
  const bounds = { width: width * 0.92, height: width * 1.26 };
  const { top, right } = sheetInsets(bounds, ratio);
  const w = bounds.width - right * 2;
  const h = bounds.height - top * 2;
  const size = Math.min(w, h);
  const sign = system.icon === 'stack' ? 1 : -1;
  const fontSize = Math.max(12, Math.min(24, width * 0.086));
  return (
    <View style={{ width, height: width * 1.38, alignItems: 'center', justifyContent: 'center' }}>
      <View style={{ width: w, height: h }}>
        {n >= 2 && (
          <View
            style={[
              styles.sheet,
              {
                backgroundColor: system.tint,
                transform: [{ translateY: -size * 0.036 }, { rotate: sign * 4 + 'deg' }],
              },
            ]}
          />
        )}
        {n >= 3 && (
          <View
            style={[
              styles.sheet,
              {
                backgroundColor: '#fffdf6',
                transform: [{ translateY: -size * 0.018 }, { rotate: sign * -3.8 + 'deg' }],
              },
            ]}
          />
        )}
        <View
          style={[
            styles.sheet,
            {
              elevation: 4,
              overflow: 'hidden',
              transform: [{ rotate: n === 1 ? '0deg' : -sign * 1.4 + 'deg' }],
            },
          ]}
        >
          <Picture name={scan.image} turns={scan.turns} loaded={loaded} />
        </View>
        <View
          style={{
            position: 'absolute',
            top: h + Math.min(22, width * 0.085),
            width,
            left: (w - width) / 2,
            flexDirection: 'row',
            justifyContent: 'center',
            alignItems: 'center',
            gap: 7,
          }}
        >
          <Icon name={system.icon} color={system.color} size={fontSize * 1.18} />
          <Text
            adjustsFontSizeToFit
            numberOfLines={1}
            style={{ color: ink, fontFamily: 'serif', fontStyle: 'italic', fontSize, flexShrink: 1 }}
          >
            {t(system.name)}
          </Text>
        </View>
      </View>
    </View>
  );
}
const styles = StyleSheet.create({
  sheet: { ...StyleSheet.absoluteFillObject, borderRadius: 4, backgroundColor: '#f7f4ec', elevation: 2 },
});

export function Cover({ index, id, width }: { index: Library; id: string; width: number }) {
  const book = index.book(id);
  const scan = book?.cover && index.page(book.cover);
  const size = width / 250;
  return (
    <View
      style={{
        width,
        height: width * 1.38,
        borderRadius: width * 0.055,
        borderTopLeftRadius: 4,
        borderBottomLeftRadius: 4,
        overflow: 'hidden',
        backgroundColor: book.color,
        elevation: 5,
        alignItems: 'center',
        justifyContent: 'center',
      }}
    >
      {scan ? (
        <Picture name={scan.image} turns={scan.turns} />
      ) : (
        <>
          <View
            style={{
              position: 'absolute',
              top: 0,
              bottom: 0,
              left: width * 0.046,
              width: width * 0.028,
              backgroundColor: '#0002',
              borderRightWidth: 1,
              borderColor: '#fff4',
            }}
          />
          <View
            style={{
              position: 'absolute',
              top: 0,
              bottom: 0,
              right: width * 0.068,
              width: width * 0.043,
              backgroundColor: '#0003',
              borderLeftWidth: 1,
              borderColor: '#fff2',
            }}
          />
          <View style={{ width: '67%', padding: 3 * size, marginBottom: '27%', backgroundColor: '#f8eed6' }}>
            <View
              style={{
                borderWidth: 1,
                borderColor: '#c4ad83',
                paddingHorizontal: 5 * size,
                paddingVertical: 17 * size,
                alignItems: 'center',
                gap: 5,
              }}
            >
              <Text
                numberOfLines={3}
                adjustsFontSizeToFit
                style={{
                  fontFamily: 'serif',
                  fontStyle: 'italic',
                  fontSize: Math.max(12, 22 * size),
                  textAlign: 'center',
                  color: ink,
                }}
              >
                {book.name}
              </Text>
            </View>
          </View>
        </>
      )}
    </View>
  );
}

type Props = {
  index: Library;
  shelf: Shelf;
  active: boolean;
  previews: Previews;
  open: (id: string) => void;
  organize: () => void;
  create: () => void;
};
export function Carousel(props: Props) {
  const [box, measure] = useState({ width: 0, height: 0 });
  return (
    <View style={{ flex: 1, overflow: 'hidden' }} onLayout={(e) => measure(e.nativeEvent.layout)}>
      {box.width > 0 && box.height > 0 && <Track key={box.width + ':' + box.height} {...props} {...box} />}
    </View>
  );
}

// Use the card's place on the whole shelf. Changing focus after a swipe
// doesn't move the track or replace the native animation of a visible card.
function Slide({
  offset,
  index,
  stride,
  active,
  children,
}: {
  offset: Animated.Value;
  index: number;
  stride: number;
  active: boolean;
  children: React.ReactNode;
}) {
  const transform = useMemo(() => {
    const translateX = Animated.add(offset, index * stride);
    const scale = translateX.interpolate({
      inputRange: [-stride, 0, stride],
      outputRange: [0.88, 1, 0.88],
      extrapolate: 'clamp',
    });
    return [{ translateX }, { scale }];
  }, [offset, index, stride]);
  return (
    <Animated.View
      pointerEvents={active ? 'auto' : 'none'}
      importantForAccessibility={active ? 'auto' : 'no-hide-descendants'}
      style={[StyleSheet.absoluteFill, { alignItems: 'center', justifyContent: 'center', transform }]}
    >
      {children}
    </Animated.View>
  );
}

function Track({
  index,
  shelf,
  active,
  previews,
  open,
  organize,
  create,
  width,
  height,
}: Props & { width: number; height: number }) {
  const { keys, current, show, order } = shelf;
  const pos = keys.indexOf(current);
  const w = Math.max(52, Math.min(width * 0.69, (height - 54) / 1.38, 335));
  const stride = width * 0.5 + w * 0.44 - Math.min(14, width * 0.04);
  const center = -pos * stride;
  const [offset] = useState(() => new Animated.Value(center));
  const busy = useRef(false);
  const live = useRef({ keys, id: current, active });
  live.current = { keys, id: current, active };
  // A press can start on a departing cover and finish after the snap.
  function canPress(id: string) {
    return !busy.current && live.current.active && live.current.id === id;
  }
  useLayoutEffect(() => {
    // Also follow insertions, removals and programmatic focus changes.
    offset.setValue(center);
    busy.current = false;
    return () => offset.stopAnimation();
  }, [offset, center, current]);
  function settle(by: number) {
    const next = keys[pos + by];
    const change = by !== 0 && !!next;
    busy.current = true;
    Animated.timing(offset, {
      toValue: change ? -(pos + by) * stride : center,
      duration: change ? 275 : 190,
      easing: Easing.out(Easing.cubic),
      useNativeDriver: true,
    }).start(({ finished }) => {
      if (!finished) return;
      if (change && live.current.keys.includes(next)) show(next);
      else {
        offset.setValue(center);
        busy.current = false;
      }
    });
  }
  // Include movement before the child Pressable hands the gesture to the track.
  const start = useRef({ x: 0, y: 0 });
  const pan = PanResponder.create({
    onStartShouldSetPanResponderCapture: ({ nativeEvent: e }) => {
      start.current = { x: e.pageX, y: e.pageY };
      return false;
    },
    onMoveShouldSetPanResponderCapture: ({ nativeEvent: e }) => {
      const dx = Math.abs(e.pageX - start.current.x);
      return !busy.current && dx > 7 && dx > Math.abs(e.pageY - start.current.y);
    },
    onPanResponderMove: ({ nativeEvent: e }) => {
      const dx = e.pageX - start.current.x;
      const edge = (pos === 0 && dx > 0) || (pos === keys.length - 1 && dx < 0);
      offset.setValue(center + (edge ? dx * 0.13 : Math.max(-stride, Math.min(stride, dx))));
    },
    onPanResponderRelease: ({ nativeEvent: e }, g) => settle(step(e.pageX - start.current.x, g.vx, width)),
    onPanResponderTerminate: () => settle(0),
  });
  return (
    <View testID="carousel" style={{ flex: 1 }} {...pan.panHandlers}>
      {/* The next card's far neighbour enters the viewport before release. */}
      {[-2, -1, 0, 1, 2].map((i) => {
        const id = keys[pos + i];
        if (!id) return null;
        const enabled = active && i === 0;
        const add = id === FIRST || id === LAST;
        const collection = id === STACK || id === RECENT ? id : null;
        const system = collection && systemCovers[collection];
        const scan = collection ? index.page(previews[collection]) : null;
        const title = add ? t('Создать тетрадь') : system ? t(system.name) : index.book(id).name;
        return (
          <Slide key={id} offset={offset} index={pos + i} stride={stride} active={enabled}>
            <Pressable
              testID={i === 0 ? 'card-' + id : undefined}
              accessible={enabled}
              focusable={enabled}
              disabled={!enabled}
              accessibilityLabel={title}
              accessibilityRole="button"
              onPress={() => {
                if (canPress(id)) add ? create() : open(id);
              }}
              onLongPress={
                add || system
                  ? undefined
                  : () => {
                      if (canPress(id)) organize();
                    }
              }
              style={({ pressed }) => ({ alignItems: 'center', opacity: pressed ? 0.86 : 1 })}
            >
              {add ? (
                <View
                  style={{
                    width: w,
                    height: w * 1.38,
                    borderRadius: 14,
                    borderWidth: 1.5,
                    borderStyle: 'dashed',
                    borderColor: '#9cbaab',
                    backgroundColor: '#f0f4eb',
                    alignItems: 'center',
                    justifyContent: 'center',
                    gap: 14,
                  }}
                >
                  <View style={{ padding: 11, borderRadius: 30, backgroundColor: green }}>
                    <Icon name="plus" color="white" size={27} />
                  </View>
                  <Text
                    numberOfLines={2}
                    adjustsFontSizeToFit
                    style={{ fontSize: 18, fontWeight: '600', textAlign: 'center', color: green }}
                  >
                    {title}
                  </Text>
                </View>
              ) : collection && system && scan ? (
                <PaperStack
                  key={scan.image + ':' + (scan.turns ?? 0)}
                  scan={scan}
                  width={w}
                  count={shelf[collection].length}
                  system={system}
                />
              ) : (
                <Cover index={index} id={id} width={w} />
              )}
              {order.favorites.includes(id) && (
                <View
                  style={{
                    position: 'absolute',
                    right: w * 0.14,
                    top: 0,
                    backgroundColor: '#f2d08d',
                    paddingHorizontal: 4,
                    paddingTop: 6,
                    paddingBottom: 8,
                    borderBottomLeftRadius: 5,
                    borderBottomRightRadius: 5,
                    elevation: 7,
                  }}
                >
                  <Icon name="star" size={17} color="#6b4819" />
                </View>
              )}
              {!add && !system && !!index.book(id).cover && (
                <Text
                  numberOfLines={1}
                  style={{
                    position: 'absolute',
                    top: w * 1.38 + 9,
                    width: w,
                    textAlign: 'center',
                    fontSize: 16,
                    color: ink,
                  }}
                >
                  {title}
                </Text>
              )}
            </Pressable>
          </Slide>
        );
      })}
    </View>
  );
}
