import { Pressable, requireNativeComponent, ViewProps } from 'react-native';

export const paths = {
  star: 'M12 2L15 8.5L22 9.4L17 14.4L18.3 21.4L12 18L5.7 21.4L7 14.4L2 9.4L9 8.5Z',
  book: 'M6 3H18Q20 3 20 5V19Q20 21 18 21H6Q4 21 4 19V5Q4 3 6 3ZM8 3V21 M13 3V11L15 9L17 11V3',
  camera:
    'M5 7H7L9 4H15L17 7H19Q22 7 22 10V17Q22 20 19 20H5Q2 20 2 17V10Q2 7 5 7ZM16 13A4 4 0 1 1 8 13A4 4 0 0 1 16 13Z',
  stack: 'M12 3L22 8L12 13L2 8ZM2 12L12 17L22 12 M2 16L12 21L22 16',
  settings:
    'M10 2H14L14.7 4.8L17 6L19.7 5.3L21.7 8.7L19.7 10.8V13.2L21.7 15.3L19.7 18.7L17 18L14.7 19.2L14 22H10L9.3 19.2L7 18L4.3 18.7L2.3 15.3L4.3 13.2V10.8L2.3 8.7L4.3 5.3L7 6L9.3 4.8ZM15.5 12A3.5 3.5 0 1 1 8.5 12A3.5 3.5 0 0 1 15.5 12Z',
  close: 'M5 5L19 19 M5 19L19 5',
  back: 'M20 12H4L11 5M4 12L11 19',
  check: 'M4 12L10 18L20 6',
  down: 'M5 9L12 16L19 9',
  trash: 'M3 6H21 M9 6V3H15V6 M6 6L7 21H17L18 6 M10 10V17 M14 10V17',
  restore: 'M3 10H9M3 10V4 M3 10Q6 2 14 4A8.5 8.5 0 1 1 5 18',
  edit: 'M4 15L16 3Q17 2 18 3L21 6Q22 7 21 8L9 20L3 21ZM14 5L19 10',
  import: 'M12 3V15M6 9L12 15L18 9M3 15V19Q3 21 5 21H19Q21 21 21 19V15',
  pending: 'M3 3L21 21 M9 5H20 M4 10H6 M14 10H20 M4 15H11 M19 15H20 M4 20H13',
  blank: 'M6 3H14L19 8V20Q19 21 18 21H6Q5 21 5 20V4Q5 3 6 3ZM14 3V8H19',
  done: 'M4 6H20M4 11H15M4 16H10M13 17L16 20L22 13',
  partial: 'M4 6H20M4 11H14M4 16H12M19 11V16M19 20V20.15',
  error: 'M11 4Q12 2 13 4L22 19Q23 21 21 21H3Q1 21 2 19ZM12 10V14M12 17V17.1',
  waiting: 'M5 3H19M5 21H19M7 3V7L12 12L17 7V3M7 21V17L12 12L17 17V21',
  sending: 'M21 12A9 9 0 1 1 12 3',
  send: 'M3 8V3H8 M16 3H21V8 M21 16V21H16 M8 21H3V16 M8 9H16 M12 9V16',
  text: 'M4 5H20M4 10H20M4 15H20M4 20H13',
  select: 'M3 6Q3 4 5 4H17V16H3ZM7 10L10 13L14 8 M7 20H21V8',
  move: 'M4 3H13V7M13 17V21H4V3M9 12H22L17 7M22 12L17 17',
  original:
    'M4 4H20Q22 4 22 6V18Q22 20 20 20H4Q2 20 2 18V6Q2 4 4 4ZM2 17L8 11L13 16L17 12L22 17M17 8A1.4 1.4 0 1 1 14.2 8A1.4 1.4 0 1 1 17 8Z',
  rotate: 'M4 4V10H10M4 10A8.5 8.5 0 1 1 5 17',
  number: 'M10 3L6 21M18 3L14 21M4 9H21M3 15H20',
  history: 'M3 10H8M3 10V5 M3 10A9 9 0 1 1 4 17M12 7V12L16 14',
  copy: 'M9 9H21V21H9ZM5 15H3V3H15V5',
  switch: 'M3 9A9 9 0 0 1 19 6L21 9M21 4V9H16 M21 15A9 9 0 0 1 5 18L3 15M3 20V15H8',
  bolt: 'M14 2L4 14H11L10 22L20 10H13Z',
  focus: 'M3 9V3H9M15 3H21V9M21 15V21H15M9 21H3V15M16 12A4 4 0 1 1 8 12A4 4 0 1 1 16 12Z',
  light:
    'M16 12A4 4 0 1 1 8 12A4 4 0 1 1 16 12ZM12 2V4M12 20V22M2 12H4M20 12H22M5 5L6.5 6.5M17.5 17.5L19 19M5 19L6.5 17.5M17.5 6.5L19 5',
  pause: 'M8 5V19M16 5V19',
  play: 'M6 4L20 12L6 20Z',
  stop: 'M5 5H19V19H5Z',
  queue: 'M4 5H20M4 11H12M4 17H10M22 16A4.5 4.5 0 1 1 13 16A4.5 4.5 0 1 1 22 16ZM17.5 14V16L19 17',
  cover: 'M4 3H20V21H4ZM8 3V21M11 8H17V12H11',
  edgeLeft: 'M4 4H17Q20 4 20 7V17Q20 20 17 20H4 M12 12H2M6 8L2 12L6 16',
  edgeRight: 'M20 4H7Q4 4 4 7V17Q4 20 7 20H20 M12 12H22M18 8L22 12L18 16',
  edgeTop: 'M4 4V17Q4 20 7 20H17Q20 20 20 17V4 M12 12V2M8 6L12 2L16 6',
  edgeBottom: 'M4 20V7Q4 4 7 4H17Q20 4 20 7V20 M12 12V22M8 18L12 22L16 18',
  contrast: 'M21 12A9 9 0 1 1 3 12A9 9 0 1 1 21 12ZM12 3V21 M9 4V20 M6 6V18',
  blocked: 'M4 4L20 20M3 8V18Q3 21 6 21H16M8 3H18Q21 3 21 6V16',
  bounds: 'M3 9V3H9M15 3H21V9M21 15V21H15M9 21H3V15M8 7H16V17H8Z',
  hold: 'M7 3H17Q19 3 19 5V19Q19 21 17 21H7Q5 21 5 19V5Q5 3 7 3ZM10 9V15M14 9V15',
  next: 'M5 5L12 12L5 19M12 5L19 12L12 19',
  plus: 'M3 12H21 M12 3V21',
};
export type IconName = keyof typeof paths;
const Glyph = requireNativeComponent<ViewProps & { strokes: string; ink: string }>('BuddyIcon');
export function Icon({
  name,
  size = 24,
  color = '#116349',
}: {
  name: IconName;
  size?: number;
  color?: string;
}) {
  return (
    <Glyph pointerEvents="none" strokes={paths[name]} ink={color} style={{ width: size, height: size }} />
  );
}
export function IconButton({
  name,
  label,
  on,
  id,
  active,
  disabled,
  inert,
  danger,
  primary,
  floating,
  light,
}: {
  name: IconName;
  label: string;
  on: () => void;
  id?: string;
  active?: boolean;
  disabled?: boolean;
  inert?: boolean;
  danger?: boolean;
  primary?: boolean;
  floating?: boolean;
  light?: boolean;
}) {
  return (
    <Pressable
      testID={id ?? 'action-' + name}
      accessibilityLabel={label}
      accessibilityRole="button"
      accessibilityState={{ selected: active, disabled: !!disabled }}
      accessible={!inert}
      focusable={!inert}
      disabled={disabled || inert}
      onPress={on}
      style={({ pressed }) => [
        {
          width: 48,
          height: 48,
          alignItems: 'center',
          justifyContent: 'center',
          borderRadius: 16,
          opacity: disabled ? 0.35 : pressed ? 0.62 : 1,
          backgroundColor: primary ? '#116349' : active ? '#dcece0' : pressed ? '#829b8c21' : 'transparent',
        },
        floating && { width: 66, height: 66, borderRadius: 33, elevation: 4 },
      ]}
    >
      <Icon
        name={name}
        color={primary || light ? 'white' : danger ? '#9b3f32' : active ? '#07563d' : '#214c3f'}
        size={floating ? 30 : primary ? 26 : 24}
      />
    </Pressable>
  );
}
