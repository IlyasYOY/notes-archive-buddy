package app.notesbuddy.singlepage;

import static org.junit.Assert.*;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.*;
import java.nio.file.Files;
import java.security.MessageDigest;
import org.junit.*;
import org.junit.runner.RunWith;
import org.opencv.android.OpenCVLoader;
import org.opencv.core.*;
import org.opencv.imgcodecs.Imgcodecs;

@RunWith(AndroidJUnit4.class)
public class SinglePageTest {

  @BeforeClass
  public static void setup() {
    assertTrue(OpenCVLoader.initLocal());
  }

  private static byte[] hash(File f) throws Exception {
    return MessageDigest.getInstance("SHA-256").digest(
      Files.readAllBytes(f.toPath())
    );
  }

  @Test
  public void manualStillAndFullFallbackPreserveOriginal() throws Exception {
    var context =
      InstrumentationRegistry.getInstrumentation().getTargetContext();
    File original = File.createTempFile(
      "single-original",
      ".jpg",
      context.getCacheDir()
    );
    File scan = File.createTempFile(
      "single-scan",
      ".png",
      context.getCacheDir()
    );
    File fallback = File.createTempFile(
      "full-scan",
      ".png",
      context.getCacheDir()
    );
    Mat input = Engine02Test.makeOne(false);
    try (SinglePage detector = new SinglePage(context)) {
      assertTrue(Imgcodecs.imwrite(original.getPath(), input));
      byte[] before = hash(original);
      scan.delete();
      var accepted = new java.util.concurrent.atomic.AtomicInteger();
      var recovery = new java.util.concurrent.atomic.AtomicReference<
        SinglePage.RecoveryPlan
      >();
      SinglePage.Prepared result = detector.prepare(
        original,
        scan,
        null,
        null,
        plan -> {
          recovery.set(plan);
          assertTrue(
            "original already exists before feedback",
            original.length() > 0
          );
          assertFalse("feedback precedes PNG encoding", scan.exists());
          accepted.incrementAndGet();
        }
      );
      assertEquals(1, accepted.get());
      assertTrue(result.accepted());
      assertEquals(scan.getName(), result.name());
      assertArrayEquals(before, hash(original));
      File restored = File.createTempFile(
        "restored-crop",
        ".png",
        context.getCacheDir()
      );
      try {
        SinglePage.recreateCrop(original, restored, recovery.get());
        assertArrayEquals(
          "exact deterministic crop after restart",
          hash(scan),
          hash(restored)
        );
        assertArrayEquals(before, hash(original));
      } finally {
        restored.delete();
      }
      Mat cropped = Imgcodecs.imread(scan.getPath());
      try {
        assertFalse(cropped.empty());
        assertTrue(cropped.cols() < input.cols());
        assertTrue(cropped.rows() < input.rows());
      } finally {
        cropped.release();
      }
      SinglePage.fullOriginal(original, fallback);
      Mat full = Imgcodecs.imread(fallback.getPath()),
        decoded = Imgcodecs.imread(original.getPath());
      try {
        assertEquals(decoded.size(), full.size());
        assertEquals(0, Core.norm(decoded, full, Core.NORM_INF), 0.0);
      } finally {
        full.release();
        decoded.release();
      }
      assertArrayEquals(before, hash(original));
      Mat blank = new Mat(input.size(), input.type(), new Scalar(85, 85, 85));
      try {
        assertTrue(Imgcodecs.imwrite(original.getPath(), blank));
        byte[] blankHash = hash(original);
        assertFalse(
          detector
            .prepare(original, scan, null, null, ignored ->
              accepted.incrementAndGet()
            )
            .accepted()
        );
        assertEquals("invalid still produces no feedback", 1, accepted.get());
        assertFalse("no fake scan", scan.exists());
        assertArrayEquals(blankHash, hash(original));
      } finally {
        blank.release();
      }
    } finally {
      input.release();
      original.delete();
      scan.delete();
      fallback.delete();
    }
  }

  @Test
  public void largeUncroppedFrameFitsSyncAndKeepsOriginal() throws Exception {
    var ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
    File original = File.createTempFile(
      "large-original",
      ".jpg",
      ctx.getCacheDir()
    );
    File scan = File.createTempFile("large-scan", ".png", ctx.getCacheDir());
    Mat noisy = new Mat(4200, 4000, CvType.CV_8UC3);
    try {
      assertEquals(1, MediaBounds.sample(4080, 3060));
      assertEquals(2, MediaBounds.sample(4200, 4000));
      int[] bounded = MediaBounds.fit(8192, 8192);
      assertTrue(MediaBounds.within(bounded[0], bounded[1]));
      Core.randu(noisy, 0, 256);
      assertTrue(Imgcodecs.imwrite(original.getPath(), noisy));
      noisy.release();
      byte[] before = hash(original);
      SinglePage.fullOriginal(original, scan);
      assertArrayEquals(before, hash(original));
      assertTrue(
        scan.length() > 0 && scan.length() <= MediaBounds.MAX_FILE_BYTES
      );
      Mat reduced = Imgcodecs.imread(scan.getPath());
      try {
        assertTrue(MediaBounds.within(reduced.cols(), reduced.rows()));
      } finally {
        reduced.release();
      }
    } finally {
      noisy.release();
      original.delete();
      scan.delete();
    }
  }
}
