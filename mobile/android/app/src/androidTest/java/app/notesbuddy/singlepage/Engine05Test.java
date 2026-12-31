package app.notesbuddy.singlepage;

import static org.junit.Assert.*;
import static org.opencv.imgproc.Imgproc.*;

import android.util.Log;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.opencv.android.OpenCVLoader;
import org.opencv.core.*;
import org.opencv.imgcodecs.Imgcodecs;

@RunWith(AndroidJUnit4.class)
public class Engine05Test {

  static byte[] weights;

  @BeforeClass
  public static void init() throws Exception {
    assertTrue(OpenCVLoader.initLocal());
    try (
      InputStream in = InstrumentationRegistry.getInstrumentation()
        .getTargetContext()
        .getAssets()
        .open("page.onnx")
    ) {
      weights = in.readAllBytes();
    }
  }

  static void trace(String name, Engine.Result r) {
    Log.i(
      "POC05",
      name +
        " ok=" +
        r.ok +
        " enhanced=" +
        r.enhanced +
        " ratio=" +
        r.ratio +
        " area=" +
        r.area +
        " edge=" +
        r.edgeConfidence +
        " reason=" +
        r.why +
        " norm=" +
        java.util.Arrays.toString(r.norm)
    );
  }

  static Mat low(boolean square, boolean spread) {
    int w = 1000,
      h = 1333;
    Mat out = new Mat(h, w, CvType.CV_8UC3, new Scalar(189, 190, 191));
    int l = 140,
      t = 230,
      r = square ? 860 : 790,
      b = square ? 950 : 1150;
    rectangle(
      out,
      new Point(l, t),
      new Point(r, b),
      new Scalar(202, 205, 209),
      -1
    );
    for (int y = t + 60; y < b - 15; y += 42) line(
      out,
      new Point(l + 25, y),
      new Point(r - 18, y),
      new Scalar(185, 187, 191),
      1
    );
    for (int i = 0; i < 5; i++) putText(
      out,
      "Test ink " + i + "   abc",
      new Point(l + 45, t + 90 + i * 49),
      FONT_HERSHEY_SCRIPT_SIMPLEX,
      1.2,
      new Scalar(65, 71, 80),
      2,
      LINE_AA
    );
    if (spread) {
      rectangle(
        out,
        new Point(r + 1, t),
        new Point(w - 10, b),
        new Scalar(203, 206, 210),
        -1
      );
      for (int y = t + 60; y < b - 15; y += 42) line(
        out,
        new Point(r + 5, y),
        new Point(w - 11, y),
        new Scalar(185, 187, 191),
        1
      );
      for (int k = 0; k < 10; k++) putText(
        out,
        "Next",
        new Point(r + 10, t + 90 + k * 55),
        FONT_HERSHEY_PLAIN,
        1.2,
        new Scalar(65, 71, 80),
        2
      );
    }
    return out;
  }

  @Test
  public void lowContrastSquareAndSpread() throws Exception {
    Mat a = low(false, false),
      sq = low(true, false),
      sp = low(false, true),
      blank = new Mat(a.size(), a.type(), new Scalar(190, 190, 190));
    try (
      Engine engine = new Engine(weights);
      Engine.Pool p = new Engine.Pool()
    ) {
      Engine.Result first = engine.run(a, 0, false, null, null);
      trace("faint portrait", first);
      assertTrue(first.why, first.ok);
      Point[] square = {
        new Point(140, 230),
        new Point(860, 230),
        new Point(860, 950),
        new Point(140, 950),
      };
      Engine.Result second = engine.assess(sq, square, false, null, p);
      trace("real square", second);
      assertTrue(second.why, second.ok);
      // Candidate crosses the paper boundary and ends within another sheet.
      Point[] falseWide = {
        new Point(140, 230),
        new Point(970, 230),
        new Point(970, 1150),
        new Point(140, 1150),
      };
      Engine.Result falseCandidate = engine.assess(
        sp,
        falseWide,
        false,
        null,
        p
      );
      trace("cropped spread", falseCandidate);
      assertFalse(falseCandidate.ok);
      Mat rotated = p.newMat();
      Core.rotate(sp, rotated, Core.ROTATE_90_CLOCKWISE);
      Point[] rotatedWide = {
        new Point(sp.rows() - 1150, 140),
        new Point(sp.rows() - 230, 140),
        new Point(sp.rows() - 230, 970),
        new Point(sp.rows() - 1150, 970),
      };
      assertFalse(
        "rotated partial neighboring leaf",
        engine.assess(rotated, rotatedWide, false, null, p).ok
      );
      Engine.Result empty = engine.run(blank, 0, false, null, null);
      trace("blank", empty);
      assertFalse(empty.ok);
    } finally {
      a.release();
      sq.release();
      sp.release();
      blank.release();
    }
  }
}
