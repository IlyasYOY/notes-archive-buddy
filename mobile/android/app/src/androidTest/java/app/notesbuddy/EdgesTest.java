package app.notesbuddy;

import static org.junit.Assert.*;

import android.graphics.*;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.io.FileOutputStream;
import java.util.UUID;
import org.junit.*;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class EdgesTest extends Sandbox {

  @Before
  public void setup() throws Exception {
    begin();
  }

  @After
  public void teardown() throws Exception {
    end();
  }

  // Four coloured registration marks make clipping and padding visible.
  @Override
  String image(String asset) throws Exception {
    if (!asset.startsWith("page")) return super.image(asset);
    boolean wide = asset.equals("page1.jpg");
    int w = wide ? 1000 : 640,
      h = wide ? 640 : 1000;
    Bitmap bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
    Canvas c = new Canvas(bitmap);
    c.drawColor(wide ? 0xffdce8ee : 0xffebe7d9);
    Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    p.setColor(0xffb5c3bf);
    for (int y = 136; y < h - 40; y += 56) c.drawLine(0, y, w, y, p);
    p.setColor(0xff236553);
    c.drawRect(0, h / 2 - 35, 10, h / 2 + 35, p);
    c.drawRect(w - 10, h / 2 - 35, w, h / 2 + 35, p);
    c.drawRect(w / 2 - 35, 0, w / 2 + 35, 10, p);
    c.drawRect(w / 2 - 35, h - 10, w / 2 + 35, h, p);
    p.setTypeface(Typeface.create("serif", Typeface.ITALIC));
    p.setTextSize(48);
    c.drawText(wide ? "El tiempo" : "El viaje", 46, 112, p);
    p.setColor(0xff243b51);
    p.setTextSize(30);
    String[] lines = wide
      ? new String[] { "Hoy hace sol.", "La tarde es tranquila.", "Mañana va a llover." }
      : new String[] {
        "01.  el tren    —    поезд",
        "02.  el mapa    —    карта",
        "03.  la playa    —    пляж",
        "04.  la montaña    —    гора",
        "",
        "Vamos a la playa en tren.",
        "¿Dónde está la estación?",
        "",
        "05.  el camino    —    путь",
        "06.  el puente    —    мост",
        "07.  el río    —    река",
        "",
        "El río pasa bajo el puente.",
      };
    for (int i = 0; i < lines.length; i++) c.drawText(lines[i], 46, 186 + i * 56, p);
    String name = UUID.randomUUID() + ".jpg";
    try (var out = new FileOutputStream(store.file(name))) {
      assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 97, out));
    }
    bitmap.recycle();
    names.put(name);
    return name;
  }

  private void mark(Bitmap screen, int x, int y) {
    int pixel = screen.getPixel(x, y);
    assertTrue("Missing mark at " + x + "," + y, Color.green(pixel) > Color.red(pixel) + 30);
  }

  void verify(boolean wide) {
    Rect frame = find("deck-top").getVisibleBounds();
    int w = wide ? frame.width() : Math.round(frame.height() * .64f);
    int h = wide ? Math.round(frame.width() * .64f) : frame.height();
    int x = frame.centerX(),
      y = frame.centerY();
    int d = Math.max(2, Math.round(Math.max(w, h) * .005f));
    Bitmap screen = instr.getUiAutomation().takeScreenshot();
    try {
      mark(screen, x - w / 2 + d, y);
      mark(screen, x + w / 2 - d, y);
      mark(screen, x, y - h / 2 + d);
      mark(screen, x, y + h / 2 - d);
      // Where the fixed card showed white padding, the canvas must now be visible.
      int background = screen.getPixel(frame.left / 2, y);
      if (wide) {
        assertEquals(background, screen.getPixel(x, frame.top + frame.height() / 10));
        assertEquals(background, screen.getPixel(x, frame.bottom - frame.height() / 10));
      } else {
        assertEquals(background, screen.getPixel(frame.left + frame.width() / 50, y));
        assertEquals(background, screen.getPixel(frame.right - frame.width() / 50, y));
      }
    } finally {
      screen.recycle();
    }
  }

  @Test
  public void mixed() throws Exception {
    archive(2, 2, true, true);
    open(true);
    click("Полевые заметки");
    find("deck-top");
    SystemClock.sleep(750);
    photo("portrait");
    verify(false);
    tap("deck-top");
    find("mode-scan");
    pause(850);
    back();
    find("deck-top");
    SystemClock.sleep(460);
    drag("deck-top", 0, .62f);
    find("issue-p-2");
    SystemClock.sleep(350);
    photo("wide");
    verify(true);
    Rect surface = find("deck-top").getVisibleBounds();
    Rect target = find("issue-p-2").getVisibleBounds();
    assertEquals(surface.centerY() - surface.width() * .32, target.top, 3);
    assertEquals(surface.right, target.right, 2);
    tap("issue-p-2");
    find("issue-title");
    back();
    drag("deck-top", 0, -.62f);
    tap("deck-top");
    tap("action-rotate");
    waitUntil("rotation", () -> store.read().contains(".turns"), 5000);
    pause(650);
    back();
    find("deck-top");
    SystemClock.sleep(750);
    photo("rotated");
    verify(true);
    assertTrue(calls.isEmpty());
  }
}
