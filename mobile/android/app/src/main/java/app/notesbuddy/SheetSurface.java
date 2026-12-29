package app.notesbuddy;

import android.animation.*;
import android.graphics.*;
import android.os.Build;
import android.view.*;
import android.widget.FrameLayout;
import androidx.core.graphics.PathParser;
import com.facebook.react.bridge.*;
import com.facebook.react.uimanager.*;
import com.facebook.react.uimanager.annotations.ReactProp;
import com.facebook.react.uimanager.events.RCTEventEmitter;
import java.util.HashMap;
import java.util.Map;

/** Gesture arbiter for a single sheet. Only completed actions cross the RN bridge. */
final class SheetSurface extends FrameLayout {

  static final class Manager extends ViewGroupManager<SheetSurface> {

    @Override
    public String getName() {
      return "BuddySheet";
    }

    @Override
    protected SheetSurface createViewInstance(ThemedReactContext c) {
      return new SheetSurface(c);
    }

    @Override
    public Map<String, Object> getExportedCustomDirectEventTypeConstants() {
      return java.util.Collections.singletonMap(
        "topSheet",
        java.util.Collections.singletonMap("registrationName", "onSheet")
      );
    }

    @ReactProp(name = "faces")
    public void faces(SheetSurface v, ReadableArray keys) {
      String[] ids = new String[keys.size()];
      for (int i = 0; i < ids.length; i++) ids[i] = keys.getString(i);
      v.replaceFaces(ids);
    }

    @ReactProp(name = "room")
    public void room(SheetSurface v, float room) {
      v.room = room;
      v.invalidate();
    }

    @ReactProp(name = "loadedMask")
    public void loadedMask(SheetSurface v, int mask) {
      v.loadedMask = mask;
      v.invalidate();
    }

    // This clickable native surface also receives hardware keyboard events.
    @ReactProp(name = "focusable", defaultBoolean = true)
    public void focusable(SheetSurface v, boolean enabled) {
      v.setFocusable(enabled);
    }

    @ReactProp(name = "directions")
    public void directions(SheetSurface v, int flags) {
      if (v.mode == HORIZ && v.flags != flags) v.release(0, 0);
      v.flags = flags;
      v.invalidate();
    }

    @ReactProp(name = "hints")
    public void hints(SheetSurface v, ReadableMap paths) {
      v.hints.clear();
      if (paths != null) {
        var keys = paths.keySetIterator();
        while (keys.hasNextKey()) {
          String key = keys.nextKey();
          v.hints.put(key, PathParser.createPathFromPathData(paths.getString(key)));
        }
      }
      v.invalidate();
    }

    @ReactProp(name = "ratio")
    public void ratio(SheetSurface v, float ratio) {
      v.ratio = ratio;
      v.bound();
    }

    @Override
    public void onDropViewInstance(SheetSurface v) {
      v.reset();
      super.onDropViewInstance(v);
    }
  }

  // Same flags as Deck.tsx. A missing action is also disabled for accessibility.
  static final int NEXT = 1,
    PREV = 2,
    TRASH = 4,
    SEND = 8,
    OPEN_TEXT = 16,
    SELECT = 32,
    ZOOM = 64,
    TOGGLE = 128,
    ASSIGN = 256,
    OVERVIEW = 512;
  private static final int IDLE = 0,
    PENDING = 1,
    HORIZ = 2,
    VERT = 3,
    PAN = 4,
    MULTI = 5,
    CONSUMED = 6;
  private final ThemedReactContext ctx;
  private final ScaleGestureDetector pinch;
  private final int slop, minFling;
  private VelocityTracker tracker;
  private float peak,
    grab,
    room = 1;
  private int loadedMask, steps;
  private String[] faces = {};
  private String awaiting;
  private float position;
  private ValueAnimator motion;
  private final Runnable timeout = () -> reset();
  private int mode, flags;
  private float startX, startY, lastX, lastY, dragX, dragY;
  private float zoom = 1,
    panX,
    panY,
    ratio;
  private boolean crossed;
  private float span, centerX, centerY, travel, velocity;
  private long sampleTime;
  private SheetTable spreading;
  private String identity = "";
  private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final float density;
  private final Map<String, Path> hints = new HashMap<>();
  private final Runnable hold = () -> {
    if (mode == PENDING && has(SELECT) && steps == 0) {
      mode = CONSUMED;
      performLongClick();
    }
  };

  SheetSurface(ThemedReactContext c) {
    super(c);
    ctx = c;
    setClickable(true);
    setLongClickable(true);
    density = getResources().getDisplayMetrics().density;
    slop = ViewConfiguration.get(c).getScaledTouchSlop();
    minFling = ViewConfiguration.get(c).getScaledMinimumFlingVelocity();
    setClipChildren(false);
    pinch = new ScaleGestureDetector(
      c,
      new ScaleGestureDetector.SimpleOnScaleGestureListener() {
        @Override
        public boolean onScale(ScaleGestureDetector d) {
          float next = Math.min(6, Math.max(1, zoom * d.getScaleFactor()));
          float f = next / zoom;
          // Keep the point under the fingers fixed as scale changes.
          panX = panX * f + (d.getFocusX() - getWidth() * .5f) * (1 - f);
          panY = panY * f + (d.getFocusY() - getHeight() * .5f) * (1 - f);
          zoom = next;
          bound();
          return true;
        }
      }
    );
    pinch.setQuickScaleEnabled(false);
  }

  private boolean has(int mask) {
    return (flags & mask) != 0;
  }

  private void emit(String action) {
    if (!isAttachedToWindow() || identity.isEmpty()) return;
    WritableMap map = Arguments.createMap();
    map.putString("identity", identity);
    map.putString("action", action);
    if (awaiting != null) map.putString("target", awaiting);
    ctx.getJSModule(RCTEventEmitter.class).receiveEvent(getId(), "topSheet", map);
  }

  @Override
  public boolean performClick() {
    super.performClick();
    emit("open");
    return true;
  }

  @Override
  public boolean performLongClick() {
    if (!has(SELECT) || zoom > 1) return false;
    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
    emit("select");
    return true;
  }

  private static float limit(float x, float max) {
    return Math.max(-max, Math.min(x, max));
  }

  private void bound() {
    float w = getWidth(),
      h = getHeight();
    float cw = ratio > 0 ? Math.min(w, h * ratio) : w,
      ch = ratio > 0 ? Math.min(h, w / ratio) : h;
    panX = limit(panX, Math.max(0, (cw * zoom - w) / 2));
    panY = limit(panY, Math.max(0, (ch * zoom - h) / 2));
    invalidate();
  }

  @Override
  protected void dispatchDraw(Canvas canvas) {
    int count = getChildCount();
    if (count == 0 || count != faces.length) return;
    int target = position < 0 ? count - 1 : 1;
    float p = count > 1 && ready(target) ? position : 0;
    if (has(ZOOM)) {
      canvas.save();
      canvas.clipRect(0, 0, getWidth(), getHeight());
      drawFace(canvas, 0, dragX + panX, panY + dragY, zoom, 0);
      canvas.restore();
    } else {
      drawStack(canvas, count, p);
    }
    // Draw in surface coordinates, above every transformed face. Settling
    // animations retain dragX/position after the finger has already lifted.
    drawHint(canvas);
  }

  private void drawHint(Canvas canvas) {
    float dx = lastX - startX,
      dy = lastY - startY;
    String action = dragAction(dx, dy);
    if (action == null || Math.abs(mode == HORIZ ? dx : dy) < slop) return;
    Path icon = hints.get(action);
    if (icon == null) return;
    float progress = Math.min(1, dragProgress(dx, dy));
    float x = getWidth() / 2f,
      y = getHeight() / 2f;
    if (mode == HORIZ) x = dx < 0 ? getWidth() - 40 * density : 40 * density;
    else y = dy < 0 ? getHeight() - 40 * density : 40 * density;
    float scale = density * (.76f + .24f * progress);
    canvas.save();
    canvas.translate(x, y);
    canvas.scale(scale, scale);
    paint.setStyle(Paint.Style.FILL);
    paint.setColor("trash".equals(action) ? 0xffa03e34 : 0xff116349);
    paint.setAlpha(progress >= 1 ? 255 : (int) (165 + 55 * progress));
    canvas.drawCircle(0, 0, 27, paint);
    paint.setColor(Color.WHITE);
    paint.setStyle(Paint.Style.STROKE);
    paint.setStrokeCap(Paint.Cap.ROUND);
    paint.setStrokeJoin(Paint.Join.ROUND);
    paint.setStrokeWidth(1.8f);
    if (progress >= 1) canvas.drawCircle(0, 0, 26, paint);
    canvas.translate(-12, -12);
    canvas.drawPath(icon, paint);
    canvas.restore();
  }

  private void drawFace(Canvas c, int index, float x, float y, float scale, float angle) {
    View face = getChildAt(index);
    if (!has(ZOOM) && !ready(index)) return;
    c.save();
    c.translate(x, y);
    c.scale(scale, scale, getWidth() / 2f, getHeight() / 2f);
    c.rotate(angle, getWidth() / 2f, getHeight() / 2f);
    // Native drawing bypasses the former elevated card wrappers. Keep a
    // soft edge between overlapping scans, including pale paper on paper.
    if (!has(ZOOM)) {
      paint.setStyle(Paint.Style.FILL);
      paint.setColor(0x08182e23);
      for (int i = 1; i <= 4; i++) {
        float spread = i * density;
        float radius = 9 * density + spread;
        c.drawRoundRect(
          face.getLeft() - spread,
          face.getTop() - spread + 2 * density,
          face.getRight() + spread,
          face.getBottom() + spread + 2 * density,
          radius,
          radius,
          paint
        );
      }
    }
    drawChild(c, face, getDrawingTime());
    c.restore();
  }

  // Fit the backing sheets behind the current top edge. Interpolate that edge
  // during turns so a portrait page cannot protrude below a landscape scan.
  private void drawLayer(
    Canvas c,
    int index,
    float x,
    float y,
    float scale,
    float angle,
    float width,
    float height
  ) {
    View face = getChildAt(index);
    if (face.getWidth() == 0 || face.getHeight() == 0) return;
    float fit = Math.min(1, Math.min(width / face.getWidth(), height / face.getHeight()));
    float align = (fit * face.getHeight() - height) * .5f;
    drawFace(c, index, x, y + align, scale * fit, angle);
  }

  // Run the same choreography backwards for a previous-page gesture.
  // At the layer exchange the two piles have physically separated.
  private void drawStack(Canvas c, int n, float p) {
    boolean back = p < 0;
    float t = back ? 1 + p : p;
    float ease = t * t * (3 - 2 * t);
    float arc = (float) Math.sin(Math.PI * t);
    arc *= arc;
    // At mid-turn the two sheets span about 1.65 sheet heights.
    // Fit the arc into the deck, leaving the toolbar and dock untouched.
    float fit = Math.min(1, (room - (18 * density) / getHeight()) / 1.68f);
    float scale = 1 - (1 - fit) * arc;
    c.save();
    c.scale(scale, scale, getWidth() / 2f, getHeight() / 2f);
    int moving = back ? n - 1 : 0;
    View from = getChildAt(moving);
    View to = getChildAt(back || n < 2 ? 0 : 1);
    float width = from.getWidth() + (to.getWidth() - from.getWidth()) * ease;
    float height = from.getHeight() + (to.getHeight() - from.getHeight()) * ease;
    if (t >= .5f) traveller(c, moving, n, ease, arc, width, height);
    for (int depth = Math.min(n - 1, 3); depth >= 1; depth--) {
      float layer = depth - ease;
      // The third backing face appears from behind the second.
      if (layer >= 3) continue;
      float rank = layer <= 2 ? layer : (3 - layer) * 2;
      float tilt = rank <= 1 ? -1.6f * rank : -1.6f + 3.6f * (rank - 1);
      drawLayer(
        c,
        back ? depth - 1 : depth,
        -arc * getWidth() * .022f,
        -rank * 11 * density - arc * getHeight() * .345f,
        1 - rank * .01f - arc * .235f,
        tilt,
        width,
        height
      );
    }
    if (t < .5f) traveller(c, moving, n, ease, arc, width, height);
    c.restore();
  }

  private void traveller(Canvas c, int index, int n, float ease, float arc, float width, float height) {
    float rank = n > 3 ? 0 : (n - 1) * ease;
    float tilt = n == 2 ? -1.6f : n == 3 ? 2 : 0;
    drawLayer(
      c,
      index,
      dragX + arc * getWidth() * .045f,
      dragY - rank * 11 * density + arc * getHeight() * .47f,
      1 - rank * .01f - arc * .325f,
      tilt * ease + arc * 3,
      width,
      height
    );
  }

  String faceKey(int index) {
    return index < faces.length && index < getChildCount() && ready(index) ? faces[index] : null;
  }

  // Same scale, edge alignment and tilt as drawStack at rest. Keep the
  // actual decoded deck face moving until its thumbnail is in place.
  float drawToCell(Canvas c, int index, float dx, float dy, float w, float h, float progress) {
    View front = getChildAt(0),
      face = getChildAt(index);
    float fw = face.getWidth(),
      fh = face.getHeight();
    if (fw <= 0 || fh <= 0) return 1;
    float fit = Math.min(1, Math.min(front.getWidth() / fw, front.getHeight() / fh));
    float y = (fit * fh - front.getHeight()) * .5f - index * 11 * density;
    float angle = index == 0 ? 0 : index == 1 ? -1.6f : 2;
    float scale = (1 - index * .01f) * fit;
    float target = Math.min((w - 2 * density) / fw, (h - 2 * density) / fh);
    float current = scale + (target - scale) * progress;
    drawFace(c, index, dx * progress, y + (dy - y) * progress, current, angle * (1 - progress));
    return target > 0 ? current / target : 1;
  }

  private boolean ready(int index) {
    return (loadedMask & (1 << index)) != 0;
  }

  // A completed turn stays at its last frame until React acknowledges the
  // exact target. A new touch can already be tracking the following gesture.
  private void replaceFaces(String[] keys) {
    if (java.util.Arrays.equals(keys, faces)) return;
    String top = keys.length > 0 ? keys[0] : "";
    boolean accepted = top.equals(awaiting);
    faces = keys;
    identity = top;
    if (!accepted) {
      reset();
      return;
    }
    removeCallbacks(timeout);
    awaiting = null;
    steps -= (int) Math.signum(position);
    position = 0;
    // Consume only the part of the next drag that happened while the
    // previous card was still settling. Never replay it as a jump.
    grab = mode == VERT ? (startY - lastY) / Math.max(1, getHeight()) : 0;
    if (steps != 0) postOnAnimation(this::advance);
    invalidate();
  }

  private void stopMotion() {
    if (motion == null) return;
    motion.removeAllListeners();
    motion.cancel();
    motion = null;
  }

  private void beginPinch(MotionEvent e) {
    boolean eligible =
      mode == PENDING &&
      has(OVERVIEW) &&
      e.getPointerCount() == 2 &&
      steps == 0 &&
      motion == null &&
      awaiting == null;
    release(0, 0);
    mode = MULTI;
    if (!eligible) return;
    span = distance(e);
    if (span < 6 * slop) span = 0;
    centerX = (e.getX(0) + e.getX(1)) / 2;
    centerY = (e.getY(0) + e.getY(1)) / 2;
    sampleTime = e.getEventTime();
    travel = velocity = 0;
  }

  private float distance(MotionEvent e) {
    return (float) Math.hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1));
  }

  private void trackPinch(MotionEvent e) {
    if (span == 0 || e.getPointerCount() != 2) return;
    float delta = span - distance(e);
    if (spreading == null) {
      double drift = Math.hypot((e.getX(0) + e.getX(1)) / 2 - centerX, (e.getY(0) + e.getY(1)) / 2 - centerY);
      // Once the fingers spread apart or pan together this sequence is consumed.
      if (delta < -slop || drift > Math.max(2 * slop, delta)) span = 0;
      if (span == 0 || delta < Math.max(slop * 1.5f, span * .05f)) return;
      ViewParent parent = getParent();
      while (parent != null && !(parent instanceof SheetTable)) parent = parent.getParent();
      if (!(parent instanceof SheetTable table) || !table.begin()) return;
      spreading = table;
      emit("spread");
    }
    float next = Math.max(0, Math.min(1, delta / (.55f * span)));
    long elapsed = e.getEventTime() - sampleTime;
    if (elapsed > 0) velocity = .55f * velocity + (.45f * (next - travel) * 1000) / elapsed;
    sampleTime = e.getEventTime();
    travel = next;
    spreading.drag(next);
  }

  private void finishPinch(boolean release, long time) {
    span = 0;
    if (spreading == null) return;
    spreading = null;
    float projected = travel + (time - sampleTime < 90 ? limit(velocity * .075f, .18f) : 0);
    emit(release && travel >= .3f && projected >= .47f ? "commitSpread" : "cancelSpread");
  }

  void cancelPinch() {
    finishPinch(false, 0);
  }

  private void cancelTouch() {
    cancelPinch();
    removeCallbacks(hold);
    if (tracker != null) tracker.recycle();
    tracker = null;
    if (mode == HORIZ || mode == VERT) invalidate();
    mode = IDLE;
    peak = grab = 0;
    crossed = false;
  }

  private void reset() {
    cancelTouch();
    stopMotion();
    removeCallbacks(timeout);
    awaiting = null;
    steps = 0;
    position = dragX = dragY = 0;
    zoom = 1;
    panX = panY = 0;
    invalidate();
  }

  @Override
  protected void onSizeChanged(int w, int h, int ow, int oh) {
    super.onSizeChanged(w, h, ow, oh);
    reset();
  }

  @Override
  protected void onDetachedFromWindow() {
    reset();
    super.onDetachedFromWindow();
  }

  private void advance() {
    if (motion == null && awaiting == null && steps != 0) animateTurn(0);
  }

  private void animateTurn(float speed) {
    if (awaiting != null) return;
    stopMotion();
    final float goal = Integer.signum(steps);
    final float from = position,
      dx = dragX,
      dy = dragY;
    if (goal == 0 && from == 0 && dx == 0 && dy == 0) return;
    float remaining = Math.abs(goal - from);
    long duration = dx != 0 ? 165 : Math.round(420 * Math.max(.4, Math.sqrt(remaining)));
    // Hermite interpolation. Carry release velocity into the first frame
    // and ease to rest without overshooting either endpoint.
    float initial = (speed * duration) / (1000f * Math.max(1, getHeight()));
    final float tangent = remaining == 0 || dx != 0
      ? 1.9f
      : Math.max(0, Math.min(2.4f, initial / (goal - from)));
    motion = ValueAnimator.ofFloat(0, 1);
    motion.setDuration(duration);
    motion.setInterpolator(null);
    motion.addUpdateListener(a -> {
      float u = (float) a.getAnimatedValue(),
        v = 1 - u;
      float f = u * u * (3 - 2 * u) + tangent * u * v * v;
      position = from + (goal - from) * f;
      dragX = dx * (1 - f);
      dragY = dy * (1 - f);
      invalidate();
    });
    motion.addListener(
      new AnimatorListenerAdapter() {
        @Override
        public void onAnimationEnd(Animator animation) {
          motion = null;
          if (goal == 0) return;
          int index = goal > 0 ? 1 : faces.length - 1;
          if (faces.length < 2 || !ready(index)) {
            reset();
            return;
          }
          position = goal;
          awaiting = faces[index];
          postDelayed(timeout, 1200);
          emit(goal > 0 ? "next" : "prev");
        }
      }
    );
    motion.start();
  }

  private void release(int step, float speed) {
    cancelTouch();
    if (steps != 0 || awaiting != null) {
      steps += step;
      if (awaiting == null && steps == 0) animateTurn(speed);
      return;
    }
    steps = step;
    animateTurn(speed);
  }

  // Use the locked axis for the hint, threshold feedback and release.
  private String dragAction(float dx, float dy) {
    if (mode == HORIZ && dx != 0) {
      if (dx < 0) return has(TRASH) ? "trash" : null;
      if (has(OPEN_TEXT)) return "text";
      if (has(SEND)) return "send";
    }
    if (mode == VERT && dy != 0) {
      if (has(ZOOM)) {
        if (dy > 0) return has(ASSIGN) ? "assign" : null;
        return has(TOGGLE) ? "toggle" : null;
      }
      if (dy > 0) return has(NEXT) ? "next" : null;
      return has(PREV) ? "prev" : null;
    }
    return null;
  }

  private float dragProgress(float dx, float dy) {
    return mode == HORIZ ? Math.abs(dx) / (getWidth() / 3f) : Math.abs(dy) / (getHeight() * .25f);
  }

  private boolean flick(float dy, float speed) {
    float distance = Math.abs(dy);
    return (
      mode == VERT &&
      distance >= 3 * slop &&
      distance >= peak * .8f &&
      dy * speed > 0 &&
      Math.abs(speed) > Math.max(minFling, getHeight() * .8f)
    );
  }

  @Override
  public boolean onInterceptTouchEvent(MotionEvent e) {
    return true;
  }

  @Override
  public boolean onTouchEvent(MotionEvent e) {
    final float x = e.getX(),
      y = e.getY();
    float dx = x - startX,
      dy = y - startY;
    if (has(ZOOM)) pinch.onTouchEvent(e);
    if (tracker != null) tracker.addMovement(e);
    switch (e.getActionMasked()) {
      case MotionEvent.ACTION_DOWN:
        cancelTouch();
        tracker = VelocityTracker.obtain();
        tracker.addMovement(e);
        startX = lastX = x;
        startY = lastY = y;
        mode = zoom > 1 ? PAN : PENDING;
        getParent().requestDisallowInterceptTouchEvent(true);
        if (mode == PENDING && has(SELECT) && steps == 0) postDelayed(
          hold,
          ViewConfiguration.getLongPressTimeout()
        );
        break;
      case MotionEvent.ACTION_POINTER_DOWN:
        beginPinch(e);
        break;
      case MotionEvent.ACTION_POINTER_UP:
        if (mode == MULTI) {
          trackPinch(e);
          boolean canceled = Build.VERSION.SDK_INT >= 33 && (e.getFlags() & MotionEvent.FLAG_CANCELED) != 0;
          finishPinch(!canceled, e.getEventTime());
          mode = CONSUMED;
        }
        break;
      case MotionEvent.ACTION_MOVE:
        if (mode == MULTI) trackPinch(e);
        if (mode == PENDING && Math.hypot(dx, dy) >= slop) {
          removeCallbacks(hold);
          mode = Math.abs(dx) > Math.abs(dy) * 1.2f ? HORIZ : VERT;
          if (steps == 0 && awaiting == null) {
            stopMotion();
            grab = position;
          } else if (mode == HORIZ) mode = CONSUMED;
        }
        if (mode == PAN) {
          panX += x - lastX;
          panY += y - lastY;
          bound();
        } else if (mode == HORIZ || mode == VERT) {
          String action = dragAction(dx, dy);
          if (mode == HORIZ) dragX = action != null ? dx : limit(dx / 5, 22 * density);
          else {
            peak = Math.max(peak, Math.abs(dy));
            if (steps == 0 && awaiting == null) {
              if (faces.length <= 1) dragY = limit(dy / 5, 22 * density);
              else position = limit(grab + dy / Math.max(1, getHeight()), .94f);
            }
          }
          boolean ready = action != null && dragProgress(dx, dy) >= 1;
          if (ready && !crossed) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
          crossed = ready;
          invalidate();
        }
        lastX = x;
        lastY = y;
        break;
      case MotionEvent.ACTION_UP:
        // Under load Android can deliver a complete flick with no MOVE
        // between DOWN and UP. Infer only a clearly vertical turn here.
        // Horizontal actions always require an explicit axis lock on MOVE.
        if (mode == PENDING && Math.abs(dy) >= slop && Math.abs(dy) > 1.2f * Math.abs(dx)) {
          mode = VERT;
        }
        boolean tap = mode == PENDING && Math.hypot(dx, dy) < slop;
        float speed = 0;
        if (tracker != null) {
          tracker.computeCurrentVelocity(1000);
          speed = tracker.getYVelocity();
          // A short swipe may have only one coalesced move sample.
          long ms = Math.max(1, e.getEventTime() - e.getDownTime());
          float average = (dy * 1000f) / ms;
          if (ms <= 160 && speed * dy >= 0 && Math.abs(average) > Math.abs(speed)) speed = average;
        }
        boolean idle = steps == 0 && awaiting == null;
        String event = dragProgress(dx, dy) >= 1 || flick(dy, speed) ? dragAction(dx, dy) : null;
        int vertical = "next".equals(event) ? 1 : "prev".equals(event) ? -1 : 0;
        release(vertical, speed);
        if (!idle || vertical != 0) break;
        if (event != null) emit(event);
        else if (tap) performClick();
        break;
      case MotionEvent.ACTION_CANCEL:
        release(0, 0);
        break;
    }
    return true;
  }
}
