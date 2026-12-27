package app.notesbuddy;

import android.graphics.*;
import android.view.View;
import androidx.core.graphics.PathParser;
import com.facebook.react.uimanager.*;
import com.facebook.react.uimanager.annotations.ReactProp;

/** Small stroked icons, in a 24 by 24 viewport. No platform glyph or emoji fallback. */
final class Glyph extends View {

  static final class Manager extends SimpleViewManager<Glyph> {

    @Override
    public String getName() {
      return "BuddyIcon";
    }

    @Override
    protected Glyph createViewInstance(ThemedReactContext c) {
      return new Glyph(c);
    }

    @ReactProp(name = "strokes")
    public void strokes(Glyph v, String value) {
      v.path = PathParser.createPathFromPathData(value);
      v.invalidate();
    }

    @ReactProp(name = "ink", customType = "Color")
    public void color(Glyph v, int value) {
      v.paint.setColor(value);
      v.invalidate();
    }
  }

  private Path path;
  private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

  private Glyph(ThemedReactContext c) {
    super(c);
    paint.setStyle(Paint.Style.STROKE);
    paint.setStrokeWidth(1.8f);
    paint.setStrokeCap(Paint.Cap.ROUND);
    paint.setStrokeJoin(Paint.Join.ROUND);
    setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
  }

  @Override
  protected void onDraw(Canvas c) {
    if (path == null) return;
    c.save();
    c.scale(getWidth() / 24f, getHeight() / 24f);
    c.drawPath(path, paint);
    c.restore();
  }
}
