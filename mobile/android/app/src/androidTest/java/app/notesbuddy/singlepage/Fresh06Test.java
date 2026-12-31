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
public class Fresh06Test {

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

  @Test
  public void timingAllowsSlowAnalysisButRequiresNewFrame() {
    long t = 10_000,
      ts = 100_000_000_000L,
      armed = 9_900;
    for (long duration : new long[] { 70, 530, 550, 564, 790 }) {
      long end = t + duration,
        newStart = end + 25,
        done = newStart + 18;
      assertTrue(
        "analysis duration " + duration,
        FreshFrame.candidate(t, end, armed)
      );
      assertTrue(
        FreshFrame.next(t, ts, newStart, ts + (newStart - t) * 1_000_000)
      );
      assertTrue(FreshFrame.canFire(t, newStart, done, done + 20));
      if (duration >= 530) assertFalse(
        "old 350ms gate refused",
        end - t <= 350
      );
    }
    assertFalse(FreshFrame.candidate(t, t + 801, armed));
    assertFalse(FreshFrame.candidate(t, t + 550, t + 1));
    assertFalse(FreshFrame.next(t, ts, t + 560, ts));
    assertFalse(FreshFrame.next(t, ts, t + 560, ts - 5_000_000));
    assertFalse(
      "queued old frame",
      FreshFrame.next(t, ts, t + 560, ts + 30_000_000)
    );
    assertFalse(FreshFrame.next(t, ts, t + 1001, ts + 1001_000_000L));
    assertFalse(FreshFrame.canFire(t, t + 560, t + 750, t + 751));
    assertFalse(FreshFrame.canFire(t, t + 560, t + 575, t + 776));
  }

  @Test
  public void samePageMotionAndTurnGuard() throws Exception {
    Mat still = Engine02Test.makeOne(false),
      other = Engine02Test.makeOne(true),
      moved = new Mat(),
      partial = new Mat(),
      slight = new Mat();
    Mat a = Engine02Test.preview(still),
      b = Engine02Test.preview(other);
    try (
      Engine engine = new Engine(weights);
      Engine.Pool p = new Engine.Pool()
    ) {
      Engine.Result result = engine.run(a, 1000, true, null, null);
      assertTrue(result.why, result.ok);
      assertTrue(FreshFrame.scene(result.snapshot, a, result.identity));
      assertFalse(
        "different leaf",
        FreshFrame.scene(result.snapshot, b, result.identity)
      );
      Mat tr = p.add(new Mat(2, 3, CvType.CV_64F));
      tr.put(0, 0, 1, 0, 38, 0, 1, 8);
      warpAffine(a, moved, tr, a.size(), INTER_LINEAR, Core.BORDER_REPLICATE);
      assertFalse(
        "moving paper",
        FreshFrame.scene(result.snapshot, moved, result.identity)
      );
      tr.put(0, 0, 1, 0, 2, 0, 1, 1);
      warpAffine(a, slight, tr, a.size(), INTER_LINEAR, Core.BORDER_REPLICATE);
      assertTrue(
        "very slight steady displacement",
        FreshFrame.scene(result.snapshot, slight, result.identity)
      );
      a.copyTo(partial);
      rectangle(
        partial,
        new Point(a.cols() * .5, a.rows() * .2),
        new Point(a.cols() * .88, a.rows() * .82),
        new Scalar(170, 170, 170),
        -1
      );
      assertFalse(
        "partial page turn",
        FreshFrame.scene(result.snapshot, partial, result.identity)
      );
    } finally {
      still.release();
      other.release();
      a.release();
      b.release();
      moved.release();
      partial.release();
      slight.release();
    }
  }
}
