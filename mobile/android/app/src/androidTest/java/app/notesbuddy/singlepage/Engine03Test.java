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

@RunWith(AndroidJUnit4.class)
public class Engine03Test {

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

  static void trace(String tag, Engine.Result r) {
    Log.i(
      "POC03-test",
      tag +
        " ok=" +
        r.ok +
        " score=" +
        r.identityScore +
        " registered=" +
        r.registeredInliers +
        " roi=" +
        r.roi +
        " why=" +
        r.why
    );
  }

  static void marks(Mat page, boolean different) {
    java.util.Random rnd = new java.util.Random(different ? 55 : 33);
    for (int i = 0; i < 70; i++) {
      int x = 475 + rnd.nextInt(950),
        y = 485 + rnd.nextInt(1610);
      putText(
        page,
        Integer.toHexString(rnd.nextInt(255)),
        new Point(x, y),
        FONT_HERSHEY_PLAIN,
        2.4,
        new Scalar(45, 55, 65),
        2,
        LINE_AA
      );
    }
  }

  @Test
  public void testRegistrationAndIndependentIdentity() throws Exception {
    Mat still = Engine02Test.makeOne(false),
      other = Engine02Test.makeOne(true),
      transformed = new Mat(),
      blurred = new Mat(),
      empty = new Mat(still.size(), still.type(), new Scalar(85, 85, 85));
    marks(still, false);
    marks(other, true);
    Mat preview = Engine02Test.preview(still);
    Mat small = new Mat();
    resize(preview, small, new Size(720, 720), 0, 0, INTER_AREA);
    try (
      Engine engine = new Engine(weights);
      Engine.Pool pool = new Engine.Pool()
    ) {
      Engine.Result ref = engine.run(small, 1000, true, null, null);
      assertTrue(ref.why, ref.ok);
      Registration.Match match = Registration.find(ref.snapshot, still, pool);
      assertNotNull(
        "distinctive, distributed ink should recover the different crop",
        match
      );
      Log.i(
        "POC03-test",
        "registered inliers=" +
          match.inliers +
          " coverage=" +
          match.coverage +
          " error=" +
          match.error
      );
      assertNull(
        "different page, same ruled paper",
        Registration.find(ref.snapshot, other, pool)
      );
      Engine.Result reg = engine.run(
        still,
        0,
        false,
        new Engine.Expectation(null, ref.identity, ref.snapshot),
        null
      );
      trace("same crop", reg);
      assertTrue(reg.why, reg.ok);
      double[] wrong = ref.norm.clone();
      for (int i = 0; i < 8; i += 2) wrong[i] += .25;
      Engine.Expectation badGeometry = new Engine.Expectation(
        wrong,
        ref.identity,
        ref.snapshot
      );
      Engine.Result withWrong = engine.run(still, 0, false, badGeometry, null);
      trace("wrong mapping", withWrong);
      assertTrue(withWrong.why, withWrong.ok);
      Engine.Result different = engine.run(other, 0, false, badGeometry, null);
      trace("different", different);
      assertFalse(different.ok);
      Mat transform = new Mat(2, 3, CvType.CV_64F);
      transform.put(0, 0, .94, .018, 62, -.018, .94, 88);
      warpAffine(
        still,
        transformed,
        transform,
        still.size(),
        INTER_LINEAR,
        Core.BORDER_REPLICATE
      );
      transform.release();
      GaussianBlur(transformed, blurred, new Size(3, 3), .7);
      blurred.convertTo(blurred, -1, .85, 17);
      Engine.Result res = engine.run(blurred, 0, false, badGeometry, null);
      trace("scaled and blur", res);
      assertTrue(res.why, res.ok);
      Engine.Result nil = engine.run(empty, 0, false, badGeometry, null);
      trace("empty", nil);
      assertFalse(nil.ok);
    } finally {
      still.release();
      other.release();
      transformed.release();
      blurred.release();
      empty.release();
      preview.release();
      small.release();
    }
  }
}
