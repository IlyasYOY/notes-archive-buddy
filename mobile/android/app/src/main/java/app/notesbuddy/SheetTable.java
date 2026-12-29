package app.notesbuddy;

import android.animation.*;
import android.content.Context;
import android.graphics.Canvas;
import android.os.SystemClock;
import android.view.*;
import android.widget.FrameLayout;
import com.facebook.react.bridge.Arguments;
import com.facebook.react.uimanager.*;
import com.facebook.react.uimanager.annotations.ReactProp;
import com.facebook.react.uimanager.events.RCTEventEmitter;
import java.util.*;

/** Two live children: the collection and, only during a visit, its virtualized table. */
final class SheetTable extends FrameLayout implements ReactPointerEventsView {

  static final class Manager extends ViewGroupManager<SheetTable> {

    public String getName() {
      return "BuddyTable";
    }

    protected SheetTable createViewInstance(ThemedReactContext context) {
      return new SheetTable(context);
    }

    public Map<String, Object> getExportedCustomDirectEventTypeConstants() {
      return Collections.singletonMap("topFolded", Collections.singletonMap("registrationName", "onFolded"));
    }

    @ReactProp(name = "reduced")
    public void reduced(SheetTable view, boolean reduced) {
      view.reduced = reduced;
      if (reduced && view.animation != null) view.animation.end();
    }

    @ReactProp(name = "phase")
    public void phase(SheetTable view, String phase) {
      view.change(phase);
    }
  }

  private String phase = "deck";
  private float progress, finger;
  private long deadline;
  private ValueAnimator animation;
  private SheetSurface deck;
  private final ArrayList<View> cells = new ArrayList<>();
  private final View[] layers = new View[3];
  private final int[] origin = new int[2],
    point = new int[2];
  private View header, footer;
  private boolean waiting, loading, reduced;

  boolean motionEnabled() {
    return !reduced && ValueAnimator.areAnimatorsEnabled();
  }

  public SheetTable(Context context) {
    super(context);
  }

  boolean begin() {
    if (!phase.equals("deck")) return false;
    finger = 0;
    return true;
  }

  void drag(float value) {
    finger = value;
    invalidate();
  }

  private void stop() {
    if (animation != null) {
      animation.removeAllListeners();
      animation.cancel();
      animation = null;
    }
  }

  private void change(String next) {
    if (phase.equals(next)) return;
    stop();
    phase = next;
    waiting = !phase.equals("deck");
    deadline = SystemClock.uptimeMillis() + 240;
    if (!waiting) finish(0);
    invalidate();
  }

  private void finish(float goal) {
    waiting = false;
    progress = goal;
    if (deck != null) deck.setAlpha(1);
    if (getChildCount() > 0) getChildAt(0).setAlpha(1);
    deck = null;
    cells.clear();
    Arrays.fill(layers, null);
    header = footer = null;
    invalidate();
    if (phase.equals("closing") && getContext() instanceof ThemedReactContext context) {
      context.getJSModule(RCTEventEmitter.class).receiveEvent(getId(), "topFolded", Arguments.createMap());
    }
  }

  private void settle(float goal) {
    waiting = false;
    if (progress == goal || !motionEnabled()) {
      finish(goal);
      return;
    }
    animation = ValueAnimator.ofFloat(progress, goal);
    animation.setDuration(Math.round(365 * Math.sqrt(Math.abs(goal - progress))));
    animation.addUpdateListener(a -> {
      progress = (float) a.getAnimatedValue();
      invalidate();
    });
    animation.addListener(
      new AnimatorListenerAdapter() {
        public void onAnimationEnd(Animator a) {
          animation = null;
          finish(goal);
        }
      }
    );
    animation.start();
  }

  @Override
  protected void onDetachedFromWindow() {
    stop();
    super.onDetachedFromWindow();
  }

  @Override
  protected void onSizeChanged(int w, int h, int ow, int oh) {
    if (ow == 0 || oh == 0 || phase.equals("deck")) return;
    // Android may change the container without resizing the fitted sheet.
    // Cancel an active pinch and let a settling flight remeasure its cells.
    if (phase.equals("tracking") && deck != null) deck.cancelPinch();
    if (animation != null) {
      stop();
      waiting = true;
    }
    if (waiting) deadline = SystemClock.uptimeMillis() + 240;
  }

  @Override
  public PointerEvents getPointerEvents() {
    // RN independently hit-tests Pressables, even when Android intercepts.
    return waiting || animation != null ? PointerEvents.NONE : PointerEvents.AUTO;
  }

  @Override
  public boolean onInterceptTouchEvent(MotionEvent event) {
    // Keep the original pinch stream on SheetSurface through POINTER_UP.
    return !phase.equals("tracking") && (waiting || animation != null);
  }

  private SheetSurface surface(View view) {
    if (view instanceof SheetSurface sheet) return sheet;
    if (view instanceof ViewGroup group) {
      for (int i = 0; i < group.getChildCount(); i++) {
        SheetSurface sheet = surface(group.getChildAt(i));
        if (sheet != null) return sheet;
      }
    }
    return null;
  }

  // Read actual positions after FlatList has clamped the initial scroll,
  // including a partly visible last row. Never estimate an offset from an ID.
  private void collect(View view) {
    Object tag = view.getTag(com.facebook.react.R.id.view_tag_native_id);
    if ("table-header".equals(tag)) header = view;
    else if ("table-footer".equals(tag)) footer = view;
    else if (tag instanceof String name && (name.startsWith("face:") || name.startsWith("loading:"))) {
      view.getLocationInWindow(point);
      int y = point[1] - origin[1];
      if (y >= getHeight() || y + view.getHeight() <= 0 || view.getWidth() == 0) return;
      if (name.startsWith("loading:")) loading = true;
      else {
        String key = name.substring(5);
        for (int i = 0; i < layers.length; i++) {
          if (key.equals(deck.faceKey(i))) {
            layers[i] = view;
            return;
          }
        }
        cells.add(view);
      }
    } else if (view instanceof ViewGroup group) {
      for (int i = 0; i < group.getChildCount(); i++) collect(group.getChildAt(i));
    }
  }

  private void gather() {
    cells.clear();
    Arrays.fill(layers, null);
    loading = false;
    header = footer = null;
    getLocationInWindow(origin);
    if (deck == null || !deck.isAttachedToWindow()) deck = surface(getChildAt(0));
    if (deck != null && getChildCount() > 1) collect(getChildAt(1));
  }

  private void drawAt(Canvas c, View v, float x, float y, float scale, float alpha) {
    if (alpha <= 0) return;
    c.save();
    c.translate(x, y);
    c.scale(scale, scale);
    c.translate(-v.getWidth() / 2f, -v.getHeight() / 2f);
    if (alpha < 1) c.saveLayerAlpha(0, 0, v.getWidth(), v.getHeight(), Math.round(255 * alpha));
    v.draw(c);
    if (alpha < 1) c.restore();
    c.restore();
  }

  private void bar(Canvas c, View view) {
    if (view == null) return;
    view.getLocationInWindow(point);
    drawAt(
      c,
      view,
      point[0] - origin[0] + view.getWidth() / 2f,
      point[1] - origin[1] + view.getHeight() / 2f,
      1,
      Math.max(0, 2 * progress - 1)
    );
  }

  private void spread(Canvas c) {
    float p = progress;
    deck.getLocationInWindow(point);
    float left = point[0] - origin[0],
      top = point[1] - origin[1];
    float cx = left + deck.getWidth() / 2f,
      cy = top + deck.getHeight() / 2f;
    deck.setAlpha(0);
    View collection = getChildAt(0);
    collection.setAlpha(Math.max(0, 1 - p * 2));
    drawChild(c, collection, getDrawingTime());
    c.save();
    int upper = header == null ? 0 : header.getHeight();
    int lower = footer == null ? 0 : footer.getHeight();
    c.clipRect(0, upper * p, getWidth(), getHeight() - lower * p);
    for (View cell : cells) {
      cell.getLocationInWindow(point);
      float x = point[0] - origin[0] + cell.getWidth() / 2f;
      float y = point[1] - origin[1] + cell.getHeight() / 2f;
      float scale = Math.min(
        (deck.getWidth() * .86f) / cell.getWidth(),
        (deck.getHeight() * .86f) / cell.getHeight()
      );
      drawAt(c, cell, cx + (x - cx) * p, cy + (y - cy) * p, scale + (1 - scale) * p, Math.min(1, p * 2));
    }
    for (int i = layers.length - 1; i >= 0; i--) {
      View cell = layers[i];
      if (cell == null) {
        // Back may return to an off-screen page. Fade its own face into
        // the collapsing pile instead of promoting an unrelated thumbnail.
        if (p < .68f && deck.faceKey(i) != null) {
          c.saveLayerAlpha(0, 0, getWidth(), getHeight(), Math.round(255 * (1 - p / .68f)));
          c.translate(left, top);
          deck.drawToCell(c, i, 0, 0, deck.getWidth() * .72f, deck.getHeight() * .72f, p);
          c.restore();
        }
        continue;
      }
      cell.getLocationInWindow(point);
      float dx = point[0] - origin[0] + cell.getWidth() / 2f - cx;
      float dy = point[1] - origin[1] + cell.getHeight() / 2f - cy;
      c.save();
      c.translate(left, top);
      float scale = deck.drawToCell(c, i, dx, dy, cell.getWidth(), cell.getHeight(), p);
      c.restore();
      drawAt(c, cell, cx + dx * p, cy + dy * p, scale, Math.max(0, (p - .88f) / .12f));
    }
    c.restore();
    bar(c, header);
    bar(c, footer);
  }

  @Override
  protected void dispatchDraw(Canvas c) {
    if (getChildCount() == 0) return;
    if (waiting || animation != null) {
      gather();
      boolean tracking = phase.equals("tracking");
      if (waiting && progress == 0 && phase.equals("closing")) finish(0);
      else if (
        waiting &&
        (loading ||
          deck == null ||
          deck.faceKey(0) == null ||
          (layers[0] == null && !phase.equals("closing"))) &&
        SystemClock.uptimeMillis() < deadline
      ) {
        postInvalidateOnAnimation();
      } else if (tracking) {
        if (motionEnabled() && layers[0] != null) {
          // Ease into the current span if the first decode took several frames.
          float delta = finger - progress;
          progress += Math.abs(delta) < .005f ? delta : delta * .48f;
          if (progress != finger) postInvalidateOnAnimation();
        }
      } else if (waiting) {
        float goal = phase.equals("open") ? 1 : 0;
        if (deck == null || deck.faceKey(0) == null) finish(goal);
        else settle(goal);
      }
    }
    if (progress > 0 && progress < 1 && deck != null) spread(c);
    else {
      if (deck != null) deck.setAlpha(1);
      getChildAt(0).setAlpha(1);
      drawChild(c, getChildAt(progress == 1 && getChildCount() > 1 ? 1 : 0), getDrawingTime());
    }
  }
}
