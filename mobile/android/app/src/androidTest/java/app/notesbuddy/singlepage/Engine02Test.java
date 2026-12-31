package app.notesbuddy.singlepage;

import static org.junit.Assert.*;
import static org.opencv.imgproc.Imgproc.*;

import android.content.Context;
import android.graphics.Matrix;
import android.util.Log;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.opencv.android.OpenCVLoader;
import org.opencv.core.*;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

@RunWith(AndroidJUnit4.class)
public class Engine02Test {

  private static byte[] weights;

  @BeforeClass
  public static void init() throws Exception {
    assertTrue(OpenCVLoader.initLocal());
    Context c = InstrumentationRegistry.getInstrumentation().getTargetContext();
    try (InputStream in = c.getAssets().open("page.onnx")) {
      weights = in.readAllBytes();
    }
  }

  static Mat originalFixture(boolean different) {
    Mat m = new Mat(2000, 1500, CvType.CV_8UC3, new Scalar(48, 60, 59));
    rectangle(
      m,
      new Point(160, 151),
      new Point(1350, 1885),
      new Scalar(25, 32, 35),
      -1
    );
    rectangle(
      m,
      new Point(138, 122),
      new Point(1328, 1856),
      new Scalar(227, 242, 249),
      -1
    );
    for (int y = 270; y < 1832; y += 76) line(
      m,
      new Point(175, y),
      new Point(1290, y),
      new Scalar(200, 212, 219),
      2
    );
    line(
      m,
      new Point(270, 140),
      new Point(270, 1840),
      new Scalar(145, 142, 222),
      2
    );
    String[] a = {
      "PAPER STUDIES",
      "",
      "01   Light on the river",
      "02   Clouds at noon",
      "03   A map of the hills",
      "",
      "Notes for Saturday",
      "",
      "Pack the sketchbook.",
      "Walk north along the shore.",
      "Look for shapes in the trees.",
      "",
      "Things to draw",
      "",
      "- The old wooden bridge",
      "- The view from the path",
      "- A pine cone",
      "",
      "14  /  06         01",
    };
    String[] b = {
      "FIELD RECORDS",
      "",
      "Inventory: 47 boxes",
      "Wire cable connectors",
      "Bring three sample jars",
      "",
      "Machine calibration",
      "",
      "SENSOR PORT 8",
      "Nothing to compare",
      "Humidity test 15",
      "",
      "Repair switch relay",
      "",
      "Rotate sample quickly",
      "Distribution records",
      "Final temperature",
      "",
      "25 / 09",
    };
    String[] lines = different ? b : a;
    for (int i = 0; i < lines.length; i++) putText(
      m,
      lines[i],
      new Point(290, 260 + i * 76),
      i == 0 ? FONT_HERSHEY_DUPLEX : FONT_HERSHEY_SCRIPT_SIMPLEX,
      i == 0 ? 2.15 : 1.85,
      new Scalar(114, 65, 24),
      3,
      LINE_AA
    );
    return m;
  }

  static Mat makeOne(boolean different) {
    Mat m = originalFixture(different),
      out = new Mat();
    Core.copyMakeBorder(
      m,
      out,
      333,
      333,
      250,
      250,
      Core.BORDER_CONSTANT,
      new Scalar(48, 60, 59)
    );
    m.release();
    return out;
  }

  static Mat preview(Mat still) {
    Mat crop = new Mat(still, new Rect(0, 333, 2000, 2000));
    Mat p = new Mat();
    resize(crop, p, new Size(1088, 1088), 0, 0, INTER_AREA);
    crop.release();
    return p;
  }

  static Matrix stillTransform() {
    Matrix m = new Matrix();
    m.setScale(.5f, .5f);
    return m;
  }

  static Matrix previewTransform() {
    float sc = 1088f / 4000f;
    Matrix m = new Matrix();
    m.setScale(sc, sc);
    m.postTranslate(0, -666 * sc);
    return m;
  }

  static void trace(String label, Engine.Result r) {
    Log.i(
      "POC02-test",
      label +
        " ok=" +
        r.ok +
        " why=" +
        r.why +
        " shift=" +
        r.geometryShift +
        " score=" +
        r.identityScore +
        " ratio=" +
        r.ratio +
        " roi=" +
        r.roi +
        " area=" +
        r.area
    );
  }

  @Test
  public void sensorTransformAndRotations() {
    double[] a = { .20, .08, .8, .08, .8, .93, .2, .93 };
    FrameGeometry pg = new FrameGeometry(1088, 1088, 0, previewTransform());
    float[] sensor = pg.sensorPoints(a, 1088, 1088);
    assertNotNull(sensor);
    FrameGeometry sg = new FrameGeometry(2000, 2666, 0, stillTransform());
    double[] sn = sg.stillNorm(sensor, 2000, 2666);
    assertNotNull(sn);
    assertEquals(.20, sn[0], 1e-5);
    assertEquals((333 + .08 * 2000) / 2666, sn[1], 1e-5);
    assertEquals(.8, sn[2], 1e-5);
    assertEquals((333 + .93 * 2000) / 2666, sn[5], 1e-5);
    for (int deg : new int[] { 0, 90, 180, 270 }) {
      FrameGeometry g = new FrameGeometry(1500, 2000, deg, stillTransform());
      double[] b = g.stillNorm(
        g.sensorPoints(a, g.uprightWidth(), g.uprightHeight()),
        g.uprightWidth(),
        g.uprightHeight()
      );
      assertArrayEquals(a, b, 1e-6);
    }
    assertNull(
      new FrameGeometry(1500, 2000, 0, new Matrix()).sensorPoints(a, 1500, 2000)
    );
    assertNull(sg.stillNorm(sensor, 2000, 1500));
  }

  @Test
  public void samePageAcrossDifferentStreamCrop() throws Exception {
    Mat still = makeOne(false),
      prev = preview(still),
      different = makeOne(true),
      moved = new Mat();
    try (Engine now = new Engine(weights); Engine0 old = new Engine0(weights)) {
      Engine0.Result oldPrev = old.run(prev, 1000, true, null, null);
      Log.i(
        "POC02-test",
        "old prev " +
          oldPrev.ok +
          " " +
          oldPrev.why +
          " area=" +
          oldPrev.area +
          " ratio=" +
          oldPrev.ratio
      );
      assertTrue(oldPrev.why, oldPrev.ok);
      Engine0.Result before = old.run(still, 0, false, oldPrev.norm, null);
      Log.i("POC02-test", "0.1 before: ok=" + before.ok + " " + before.why);
      assertFalse(
        "old must reproduce raw normalized coordinate mismatch",
        before.ok
      );
      assertEquals("Кадр изменился при съёмке", before.why);
      Engine.Result r = now.run(prev, 1000, true, null, null);
      trace("preview", r);
      assertTrue(r.why, r.ok);
      FrameGeometry pg = new FrameGeometry(1088, 1088, 0, previewTransform()),
        sg = new FrameGeometry(2000, 2666, 0, stillTransform());
      double[] expected = sg.stillNorm(
        pg.sensorPoints(r.norm, 1088, 1088),
        2000,
        2666
      );
      Engine.Result after = now.run(
        still,
        0,
        false,
        new Engine.Expectation(expected, r.identity),
        null
      );
      trace("0.2 same", after);
      assertTrue(after.why, after.ok);
      assertTrue(after.geometryShift < .105);
      Engine.Result other = now.run(
        different,
        0,
        false,
        new Engine.Expectation(expected, r.identity),
        null
      );
      trace("other page", other);
      assertFalse(
        "different contents must not be accepted with same geometry",
        other.ok
      );
      Engine.Result unknown = now.run(
        still,
        0,
        false,
        new Engine.Expectation(null, r.identity),
        null
      );
      trace("no usable matrix", unknown);
      // Uncalibrated geometry must require strong identity or safely reject.
      assertTrue(!unknown.ok || unknown.identityScore >= .74);
      Mat transform = new Mat(2, 3, CvType.CV_64F);
      transform.put(0, 0, 1, 0, 22, 0, 1, -19);
      warpAffine(
        still,
        moved,
        transform,
        still.size(),
        INTER_LINEAR,
        Core.BORDER_REPLICATE
      );
      transform.release();
      moved.convertTo(moved, -1, .93, 5);
      Engine.Result m = now.run(
        moved,
        0,
        false,
        new Engine.Expectation(expected, r.identity),
        null
      );
      trace("small actual motion/exposure", m);
      assertTrue(m.why, m.ok);
      Engine.Result manual = now.run(still, 0, false, null, null);
      trace("manual", manual);
      assertTrue(manual.why, manual.ok);
      // Export a generated test image only into this emulator.
      File f = new File(
        InstrumentationRegistry.getInstrumentation()
          .getTargetContext()
          .getExternalFilesDir(null),
        "fixture-camera.jpg"
      );
      Mat camera = new Mat();
      Core.rotate(still, camera, Core.ROTATE_90_COUNTERCLOCKWISE);
      assertTrue(Imgcodecs.imwrite(f.getPath(), camera));
      camera.release();
    } finally {
      still.release();
      prev.release();
      different.release();
      moved.release();
    }
  }

  @Test
  public void spreadAndEmptyStayRejected() throws Exception {
    Mat one = originalFixture(false),
      left = new Mat(one, new Rect(0, 0, 1335, 2000)),
      right = new Mat(one, new Rect(125, 0, 1375, 2000));
    Mat spread = new Mat(),
      empty = new Mat(1088, 1088, CvType.CV_8UC3, new Scalar(85, 85, 85));
    Core.hconcat(java.util.List.of(left, right), spread);
    try (Engine now = new Engine(weights); Engine0 old = new Engine0(weights)) {
      Engine0.Result a = old.run(spread, 0, false, null, null);
      Engine.Result b = now.run(spread, 0, false, null, null);
      trace("spread", b);
      assertFalse("existing spread rejection", a.ok);
      assertFalse("spread rejection maintained", b.ok);
      Engine.Result c = now.run(empty, 0, false, null, null);
      trace("empty", c);
      assertFalse(c.ok);
    } finally {
      left.release();
      right.release();
      one.release();
      spread.release();
      empty.release();
    }
  }

  @Test
  public void noStaleAutoOnInvalidFrames() throws Exception {
    Mat still = makeOne(false),
      prev = preview(still),
      empty = new Mat(1088, 1088, CvType.CV_8UC3, new Scalar(85, 85, 85));
    try (Engine now = new Engine(weights)) {
      Engine.Result a = now.run(prev, 1000, true, null, null);
      assertTrue(a.why, a.ok);
      assertFalse(a.fire);
      Engine.Result b = now.run(prev, 1170, true, null, null);
      assertFalse(b.fire);
      Engine.Result miss = now.run(empty, 1340, true, null, null);
      assertFalse(miss.ok);
      assertFalse(miss.fire);
      Engine.Result c = now.run(prev, 1510, true, null, null);
      trace("reacquired", c);
      assertTrue(c.why, c.ok);
      // Never fire on a failed frame. If the detector briefly lost the
      // page, reacquisition still needs fresh optical motion evidence.
      Engine.Result d = now.run(empty, 1680, true, null, null);
      assertFalse(d.fire);
      Engine.Result e = now.run(empty, 1850, true, null, null);
      assertFalse(e.fire);
      Engine.Result f = now.run(prev, 2020, true, null, null);
      assertFalse("after two missing frames counter resets", f.fire);
    } finally {
      still.release();
      prev.release();
      empty.release();
    }
  }

  @Test
  public void rotatedPageStillAndLiveKeepSingleLeafSafety() throws Exception {
    Mat upright = originalFixture(false),
      rotated = new Mat();
    try (Engine engine = new Engine(weights)) {
      for (int rotation : new int[] {
        Core.ROTATE_90_CLOCKWISE,
        Core.ROTATE_90_COUNTERCLOCKWISE,
      }) {
        Core.rotate(upright, rotated, rotation);
        var still = engine.run(rotated, 0, false, null, null);
        trace("rotated still " + rotation, still);
        assertTrue(still.why, still.ok);
        engine.reset(true);
        Engine.Result live = null;
        for (int i = 0; i < 4; i++) live = engine.run(
          rotated,
          1000 + i * 190,
          true,
          null,
          null
        );
        assertTrue(live.why, live.fire);
        Engine.Result same = engine.run(
          rotated,
          0,
          false,
          new Engine.Expectation(live.norm, live.identity, live.snapshot),
          null
        );
        assertTrue("rotated still identity: " + same.why, same.ok);
      }
    } finally {
      upright.release();
      rotated.release();
    }
  }

  @Test
  public void bothAxesRejectFullSpreadWithGutter() throws Exception {
    Mat left = originalFixture(false),
      right = originalFixture(true),
      spread = new Mat(),
      rotated = new Mat();
    Mat a = new Mat(left, new Rect(138, 122, 1190, 1734));
    Mat b = new Mat(right, new Rect(138, 122, 1190, 1734));
    Mat gutter = new Mat(1734, 32, CvType.CV_8UC3, new Scalar(115, 125, 130));
    Mat pages = new Mat();
    try (
      Engine engine = new Engine(weights);
      Engine.Pool pool = new Engine.Pool()
    ) {
      for (boolean seamless : new boolean[] { false, true }) {
        if (seamless) gutter.setTo(new Scalar(227, 242, 249));
        Core.hconcat(java.util.List.of(a, gutter, b), pages);
        Core.copyMakeBorder(
          pages,
          spread,
          180,
          180,
          180,
          180,
          Core.BORDER_CONSTANT,
          new Scalar(48, 60, 59)
        );
        for (int rotation : new int[] {
          -1,
          Core.ROTATE_90_CLOCKWISE,
          Core.ROTATE_180,
          Core.ROTATE_90_COUNTERCLOCKWISE,
        }) {
          if (rotation < 0) spread.copyTo(rotated);
          else Core.rotate(spread, rotated, rotation);
          Point[] q = new Point[] {
            new Point(180, 180),
            new Point(rotated.cols() - 180, 180),
            new Point(rotated.cols() - 180, rotated.rows() - 180),
            new Point(180, rotated.rows() - 180),
          };
          Engine.Result candidate = engine.assess(
            rotated,
            q,
            false,
            null,
            pool
          );
          trace("full spread guard " + seamless + " " + rotation, candidate);
          assertFalse("never accept two pages as a single leaf", candidate.ok);
          Engine.Result actual = engine.run(rotated, 0, false, null, null);
          trace("full spread run " + rotation, actual);
          // A clearly detected individual leaf is allowed; a full spread is not.
          assertFalse(actual.ok && actual.area > .72);
        }
      }
    } finally {
      a.release();
      b.release();
      left.release();
      right.release();
      gutter.release();
      pages.release();
      spread.release();
      rotated.release();
    }
  }

  @Test
  public void wideBlankRequiresManualConfirmation() throws Exception {
    Mat blank = new Mat(1400, 1900, CvType.CV_8UC3, new Scalar(48, 60, 59));
    rectangle(
      blank,
      new Point(180, 150),
      new Point(1720, 1250),
      new Scalar(227, 242, 249),
      -1
    );
    try (
      Engine engine = new Engine(weights);
      Engine.Pool pool = new Engine.Pool()
    ) {
      Point[] q = {
        new Point(180, 150),
        new Point(1720, 150),
        new Point(1720, 1250),
        new Point(180, 1250),
      };
      Engine.Result r = engine.assess(blank, q, false, null, pool);
      assertFalse(
        "no independent axis evidence; keep original for review",
        r.ok
      );
    } finally {
      blank.release();
    }
  }
}
