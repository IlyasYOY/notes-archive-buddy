import { useEffect, useRef, useState } from 'react';
import { Animated, Easing, View } from 'react-native';
import type { RefObject } from 'react';
import { sheetInsets } from './turn';

type Rect = { x: number; y: number; w: number; h: number };
type Origin = { dx: number; dy: number; scale: number };
export type Exit = 'back' | 'move' | 'fade';
export type Flight = {
  anchor: RefObject<View | null>;
  opening: boolean;
  closing: Exit | null;
  finish: () => void;
};
const center: Origin = { dx: 0, dy: 0, scale: 1 };
const measure = (view: View | null) =>
  new Promise<Rect | null>((resolve) => {
    if (!view) return resolve(null);
    // The source might disappear between the layout pass and a filter update.
    const timeout = setTimeout(() => resolve(null), 140);
    view.measureInWindow((x, y, w, h) => {
      clearTimeout(timeout);
      resolve(w > 0 && h > 0 ? { x, y, w, h } : null);
    });
  });

function relative(source: Rect, area: Rect, ratio: number): Origin {
  // Both images use contain. Fit the *ink*, not the differently shaped frames.
  const width = (r: Rect) => r.w - 2 * sheetInsets({ width: r.w, height: r.h }, ratio).right;
  return {
    dx: source.x - area.x + (source.w - area.w) / 2,
    dy: source.y - area.y + (source.h - area.h) / 2,
    scale: Math.max(0.05, Math.min(1, width(source) / width(area))),
  };
}

export function useExpand({ anchor, opening, closing, finish }: Flight) {
  const area = useRef<View>(null);
  const progress = useRef(new Animated.Value(opening ? 0 : 1)).current;
  // Retain both boxes so rotating the open scan also updates the return animation.
  const [start, setStart] = useState<{ source: Rect; dest: Rect } | 'fade' | null>(null);
  const [ratio, ready] = useState(0);
  const [size, layout] = useState('');
  const done = useRef(finish);
  done.current = finish;
  const launched = useRef(!opening);
  useEffect(() => {
    if (!size || !opening || launched.current) return;
    let live = true;
    const skip = setTimeout(() => {
      if (live && !launched.current) setStart('fade');
    }, 900);
    if (ratio)
      void Promise.all([measure(anchor.current), measure(area.current)]).then(([source, dest]) => {
        if (live && !launched.current) setStart(source && dest ? { source, dest } : 'fade');
      });
    return () => {
      live = false;
      clearTimeout(skip);
    };
  }, [size, ratio, anchor, opening]);
  useEffect(() => {
    if (!start || launched.current || closing) return;
    launched.current = true;
    const anim = Animated.timing(progress, {
      toValue: 1,
      duration: 310,
      easing: Easing.bezier(0.21, 0.7, 0.26, 1),
      useNativeDriver: true,
    });
    anim.start();
    return () => anim.stop();
  }, [progress, start, closing]);
  useEffect(() => {
    if (!closing) return;
    let active = true;
    const anim = Animated.timing(progress, {
      toValue: 0,
      duration: closing === 'fade' ? 175 : 265,
      easing: Easing.bezier(0.36, 0, 0.21, 1),
      useNativeDriver: true,
    });
    anim.start(({ finished }) => {
      if (active && finished) done.current();
    });
    return () => {
      active = false;
      anim.stop();
    };
  }, [progress, closing]);
  const from =
    closing === 'fade' || !start || start === 'fade' ? center : relative(start.source, start.dest, ratio);
  const tween = (a: number, b: number) => progress.interpolate({ inputRange: [0, 1], outputRange: [a, b] });
  const opacity = progress.interpolate({
    inputRange: [0, closing === 'move' ? 0.48 : 0.15, 1],
    outputRange: [0, 1, 1],
  });
  return {
    area,
    ready,
    layout: (w: number, h: number) => {
      if (size && size !== w + '/' + h && launched.current && !closing) {
        // A configuration change invalidates the source coordinates. Finish
        // any in-flight opening before switching to the new layout.
        progress.setValue(1);
        setStart('fade');
      }
      layout(w + '/' + h);
    },
    progress,
    imageStyle: {
      opacity: from === center ? progress : opacity,
      transform: [
        { translateX: tween(from.dx, 0) },
        { translateY: tween(from.dy, 0) },
        { scale: tween(from.scale, 1) },
      ],
    },
  };
}
