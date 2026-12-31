package app.notesbuddy;

import static org.junit.Assert.*;

import android.graphics.Matrix;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.List;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.opencv.android.OpenCVLoader;
import org.opencv.core.*;
import org.opencv.imgproc.Imgproc;

@RunWith(AndroidJUnit4.class)
public class ScannerTest {

  @BeforeClass
  public static void init() {
    assertTrue(OpenCVLoader.initLocal());
  }

  private Mat frame(Vision.Pool pool, int x, int ink, int paper, int background) {
    Mat image = pool.keep(new Mat(640, 480, CvType.CV_8U, Scalar.all(background)));
    Imgproc.rectangle(image, new Point(x, 50), new Point(x + 340, 580), Scalar.all(paper), -1);
    for (int y = 80; y < 480; y += 29) {
      Imgproc.putText(
        image,
        "Notes " + y,
        new Point(x + 30, y),
        Imgproc.FONT_HERSHEY_SIMPLEX,
        .7,
        Scalar.all(ink),
        2
      );
    }
    return image;
  }

  @Test
  public void preserveInkOnLightLabelsAgainstDarkCovers() {
    for (Scalar color : new Scalar[] { new Scalar(107, 61, 23), Scalar.all(28) }) {
      for (Scalar label : new Scalar[] { new Scalar(210, 231, 237), Scalar.all(255) }) {
        try (Vision.Pool p = new Vision.Pool()) {
          Mat cover = p.keep(new Mat(640, 480, CvType.CV_8UC3, color));
          Imgproc.rectangle(cover, new Point(95, 165), new Point(385, 310), label, -1);
          Imgproc.putText(
            cover,
            "Notes",
            new Point(113, 245),
            Imgproc.FONT_HERSHEY_SIMPLEX,
            1,
            new Scalar(60, 74, 81),
            2
          );
          Imgproc.circle(cover, new Point(320, 230), 40, new Scalar(190, 139, 86), 3);
          Mat expected = p.keep(cover.clone());
          assertEquals(0, Core.norm(expected, Vision.enhance(cover, p), Core.NORM_INF), 0);
        }
      }
    }
  }

  @Test
  public void litEdgeOfShadowedPaperIsNotALabel() {
    try (Vision.Pool p = new Vision.Pool()) {
      for (boolean gradual : new boolean[] { false, true }) {
        Mat paper = p.keep(new Mat(640, 480, CvType.CV_8UC3, Scalar.all(50)));
        for (int x = 280; x < 480; x++) {
          double value = gradual ? 50 + .9 * (x - 280) : (x < 360 ? 50 : 230);
          Imgproc.line(paper, new Point(x, 0), new Point(x, 639), Scalar.all(value));
        }
        for (int k = 0; k < 4; k++) {
          Mat page = Vision.turn(paper, k, p);
          Mat scan = Vision.enhance(page, p);
          assertTrue(Core.mean(scan).val[0] > Core.mean(page).val[0] + 20);
        }
      }
    }
  }

  @Test
  public void brightCoversKeepTheLightPageFilter() {
    try (Vision.Pool p = new Vision.Pool()) {
      for (Scalar color : new Scalar[] { new Scalar(232, 155, 66), new Scalar(185, 230, 240) }) {
        Mat cover = p.keep(new Mat(640, 480, CvType.CV_8UC3, color));
        Imgproc.rectangle(cover, new Point(95, 165), new Point(385, 310), Scalar.all(255), -1);
        Imgproc.line(cover, new Point(115, 222), new Point(365, 222), Scalar.all(80), 4);
        Mat scan = Vision.enhance(cover, p);
        // Far from the label, the existing correction uses the local background luma.
        double gray = .114 * color.val[0] + .587 * color.val[1] + .299 * color.val[2];
        assertEquals(1.13 * color.val[1] - .65 * gray + 141, scan.get(480, 240)[1], 1);
        assertTrue(scan.get(222, 240)[1] < 100);
      }
    }
  }

  @Test
  public void keepPaperCorrectionInLightAndShade() {
    try (Vision.Pool p = new Vision.Pool()) {
      for (int level : new int[] { 65, 210 }) {
        Mat paper = p.keep(new Mat(640, 480, CvType.CV_8UC3, Scalar.all(level)));
        Imgproc.line(paper, new Point(60, 250), new Point(420, 250), Scalar.all(20), 5);
        // A small reflection on a dim page should not disable correction.
        Imgproc.circle(paper, new Point(125, 80), 8, Scalar.all(245), -1);
        Mat scan = Vision.enhance(paper, p);
        assertEquals(level == 65 ? 160 : 242, scan.get(450, 240)[0], 2);
        assertTrue(scan.get(250, 240)[0] < 60);
      }
    }
  }

  @Test
  public void steadyHandInLightAndShade() {
    for (int light : new int[] { 220, 38 }) {
      ScanGate gate = new ScanGate();
      try (Vision.Pool p = new Vision.Pool()) {
        for (int i = 0; i < 3; i++) {
          Mat image = frame(p, 70 + i * 2, light / 2, light, light / 3);
          if (light < 50) Imgproc.GaussianBlur(image, image, new Size(5, 5), 1.1);
          ScanGate.Stage state = gate.inspect(image, i * 170).stage();
          assertEquals(
            "brightness " + light + " frame " + i + " " + state,
            i == 2,
            state == ScanGate.Stage.PROCESSING
          );
          if (i == 2) {
            gate.saved(340);
            assertEquals(ScanGate.Stage.DUPLICATE, gate.inspect(image, 550 + ScanGate.PAGE_TURN_MS).stage());
          }
        }
      }
    }
  }

  @Test
  public void noShotOnMovementClippingOrLostFocus() {
    try (Vision.Pool p = new Vision.Pool()) {
      Mat paper = frame(p, 70, 40, 220, 50);
      Mat moved = frame(p, 10, 40, 220, 50);
      Mat cropped = frame(p, -80, 40, 220, 50);
      Mat blank = p.keep(new Mat(640, 480, CvType.CV_8U, Scalar.all(60)));
      Mat blurred = p.mat();
      Imgproc.GaussianBlur(paper, blurred, new Size(31, 31), 7);
      for (Mat other : new Mat[] { moved, cropped, blank, blurred }) {
        ScanGate gate = new ScanGate();
        for (int i = 0; i < 6; i++) assertNotEquals(
          ScanGate.Stage.PROCESSING,
          gate.inspect(i % 2 == 0 ? paper : other, i * 170).stage()
        );
      }
      assertNull(Vision.outline(cropped));
      Mat box = p.keep(new Mat(640, 480, CvType.CV_8U, Scalar.all(224)));
      Imgproc.rectangle(box, new Point(66, 88), new Point(414, 556), Scalar.all(45), 4);
      assertNull("A printed frame is not a sheet", Vision.outline(box));
      assertNull(Vision.outline(blank));
      var warning = new ScanGate().inspect(blurred, 0);
      assertEquals(ScanGate.Stage.BLUR, warning.stage());
      assertNotNull(warning.corners());
    }
  }

  @Test
  public void trackInkWhileAnEdgeIsLostButNeverShootAPrediction() {
    try (Vision.Pool p = new Vision.Pool()) {
      Mat page = frame(p, 70, 40, 220, 50);
      Mat shifted = frame(p, 76, 40, 220, 50);
      Mat missing = p.keep(shifted.clone());
      Imgproc.rectangle(missing, new Point(0, 50), new Point(80, 580), Scalar.all(220), -1);
      ScanGate gate = new ScanGate();
      var first = gate.inspect(page, 0);
      gate.inspect(page, 160);
      var followed = gate.inspect(missing, 320);
      assertEquals(ScanGate.Stage.TRACKING, followed.stage());
      assertEquals(6, followed.corners()[0].x - first.corners()[0].x, 2);
      assertEquals(160, followed.heldMs());
      var recovered = gate.inspect(shifted, 480);
      assertEquals(ScanGate.Stage.HOLD, recovered.stage());
      assertEquals(160, recovered.heldMs());
      assertEquals(ScanGate.Stage.PROCESSING, gate.inspect(shifted, 640).stage());
      gate.inspect(page, 800);
      assertEquals(ScanGate.Stage.TRACKING, gate.inspect(missing, 960).stage());
      assertNull(gate.inspect(missing, 1240).corners());
      assertEquals(0, gate.inspect(page, 1400).heldMs());
    }
  }

  @Test
  public void backgroundAndExposureDoNotMoveTheSheet() {
    try (Vision.Pool p = new Vision.Pool()) {
      Mat a = frame(p, 70, 40, 220, 50);
      Mat background = frame(p, 73, 40, 220, 95);
      Mat dim = frame(p, 68, 32, 176, 40);
      for (int turn = 0; turn < 2; turn++) {
        for (Mat change : new Mat[] { background, dim }) {
          ScanGate gate = new ScanGate();
          Mat page = Vision.turn(a, turn, p);
          gate.inspect(page, 0);
          var stable = gate.inspect(Vision.turn(change, turn, p), 160);
          assertEquals(160, stable.heldMs());
          assertEquals(ScanGate.Stage.PROCESSING, gate.inspect(page, 320).stage());
          gate.saved(320);
          assertEquals(
            ScanGate.Stage.DUPLICATE,
            gate.inspect(Vision.turn(change, turn, p), 480 + ScanGate.PAGE_TURN_MS).stage()
          );
        }
      }
    }
  }

  @Test
  public void afterDimmedEdgeLossOnlyTheOriginalSheetCanResume() {
    try (Vision.Pool p = new Vision.Pool()) {
      Mat a = frame(p, 70, 40, 220, 50);
      Mat missing = frame(p, 68, 32, 176, 40);
      Imgproc.rectangle(missing, new Point(0, 50), new Point(80, 580), Scalar.all(176), -1);
      Mat b = frame(p, 70, 220, 220, 50);
      // Same outline and brightness, different entries.
      for (int y = 103; y < 515; y += 33) Imgproc.putText(
        b,
        "Tasks " + y,
        new Point(215, y),
        Imgproc.FONT_HERSHEY_SIMPLEX,
        .7,
        Scalar.all(40),
        2
      );
      for (boolean gap : new boolean[] { false, true }) {
        for (Mat returning : new Mat[] { a, b }) {
          ScanGate gate = new ScanGate();
          gate.inspect(a, 0);
          gate.inspect(a, 160);
          if (gap) {
            var predicted = gate.inspect(missing, 320);
            assertEquals(ScanGate.Stage.TRACKING, predicted.stage());
            assertEquals(160, predicted.heldMs());
          }
          long now = gap ? 480 : 320;
          var next = gate.inspect(returning, now);
          if (returning == a) {
            if (gap) {
              assertEquals(160, next.heldMs());
              now += 160;
              next = gate.inspect(a, now);
            }
          } else {
            assertEquals(ScanGate.Restart.CONTENT, next.restart());
            assertEquals(0, next.heldMs());
            assertEquals(160, gate.inspect(b, now + 160).heldMs());
            now += 320;
            next = gate.inspect(b, now);
          }
          assertEquals(ScanGate.Stage.PROCESSING, next.stage());
          gate.saved(now);
          now += ScanGate.PAGE_TURN_MS;
          assertEquals(ScanGate.Stage.DUPLICATE, gate.inspect(returning, now + 160).stage());
          assertEquals(ScanGate.Stage.HOLD, gate.inspect(returning == a ? b : a, now + 320).stage());
        }
      }
    }
  }

  private void expectNewSheet(Mat first, Mat second) {
    ScanGate gate = new ScanGate();
    gate.inspect(first, 0);
    gate.inspect(first, 160);
    assertEquals(ScanGate.Stage.PROCESSING, gate.inspect(first, 320).stage());
    gate.saved(500);
    long now = 500 + ScanGate.PAGE_TURN_MS;
    assertEquals(ScanGate.Stage.DUPLICATE, gate.inspect(first, now).stage());
    assertEquals(ScanGate.Stage.HOLD, gate.inspect(second, now + 160).stage());
    assertEquals(ScanGate.Stage.HOLD, gate.inspect(second, now + 320).stage());
    assertEquals(ScanGate.Stage.PROCESSING, gate.inspect(second, now + 480).stage());
  }

  @Test
  public void sharedLayoutWithDifferentEntries() {
    try (Vision.Pool p = new Vision.Pool()) {
      Mat first = frame(p, 70, 40, 220, 50);
      Mat second = frame(p, 70, 40, 220, 50);
      for (int y = 140; y < 400; y += 60) {
        Imgproc.putText(
          first,
          "Coffee",
          new Point(250, y),
          Imgproc.FONT_HERSHEY_SIMPLEX,
          .7,
          Scalar.all(30),
          2
        );
        Imgproc.putText(
          second,
          "Work",
          new Point(250, y),
          Imgproc.FONT_HERSHEY_SIMPLEX,
          .7,
          Scalar.all(30),
          2
        );
      }
      expectNewSheet(first, second);
    }
  }

  @Test
  public void aFewNewEntriesCountInEitherDirection() {
    try (Vision.Pool p = new Vision.Pool()) {
      Mat first = frame(p, 70, 40, 220, 50);
      Mat second = p.keep(first.clone());
      for (int y : new int[] { 220, 270 }) {
        Imgproc.putText(
          second,
          "Done",
          new Point(260, y),
          Imgproc.FONT_HERSHEY_SIMPLEX,
          .7,
          Scalar.all(30),
          2
        );
      }
      expectNewSheet(first, second);
      expectNewSheet(second, first);
    }
  }

  @Test
  public void sparseSheetsWithDistinctNotes() {
    try (Vision.Pool p = new Vision.Pool()) {
      Mat first = frame(p, 70, 220, 220, 50);
      Mat second = p.keep(first.clone());
      Imgproc.putText(first, "Tue", new Point(110, 130), Imgproc.FONT_HERSHEY_SIMPLEX, .7, Scalar.all(30), 2);
      Imgproc.putText(
        second,
        "Fri",
        new Point(270, 480),
        Imgproc.FONT_HERSHEY_SIMPLEX,
        .7,
        Scalar.all(30),
        2
      );
      expectNewSheet(first, second);
    }
  }

  @Test
  public void pageTurnPauseStartsAtSaveAndDoesNotBankHoldTime() {
    try (Vision.Pool p = new Vision.Pool()) {
      Mat first = frame(p, 70, 35, 225, 50);
      Mat next = frame(p, 70, 225, 225, 50);
      Imgproc.putText(
        next,
        "New page",
        new Point(180, 300),
        Imgproc.FONT_HERSHEY_SIMPLEX,
        1,
        Scalar.all(30),
        3
      );
      ScanGate gate = new ScanGate();
      gate.inspect(first, 0);
      gate.inspect(first, 160);
      assertEquals(ScanGate.Stage.PROCESSING, gate.inspect(first, 320).stage());
      // A slow save must not consume the time available to turn the page.
      gate.saved(2000);
      for (long time : new long[] { 2000, 2160, 2320, 2800, 3200, 3499 }) {
        if (time == 2800) gate.reset();
        var reading = gate.inspect(next, time);
        assertEquals(ScanGate.Stage.SAVED, reading.stage());
        assertNull(reading.corners());
        assertEquals(0, reading.heldMs());
      }
      var fresh = gate.inspect(next, 3500);
      assertEquals(ScanGate.Stage.HOLD, fresh.stage());
      assertEquals(0, fresh.heldMs());
      assertEquals(160, gate.inspect(next, 3660).heldMs());
      assertEquals(ScanGate.Stage.PROCESSING, gate.inspect(next, 3820).stage());
    }
  }

  @Test
  public void outlinesFollowMotionAndHoldRestartsAfterInterruptions() {
    ScanGate gate = new ScanGate();
    try (Vision.Pool p = new Vision.Pool()) {
      Mat page = frame(p, 70, 40, 220, 50);
      Mat moved = frame(p, 10, 40, 220, 50);
      var first = gate.inspect(page, 100);
      var second = gate.inspect(page, 260);
      assertEquals(ScanGate.Stage.HOLD, second.stage());
      assertEquals(160, second.heldMs());
      var shifted = gate.inspect(moved, 420);
      assertEquals(ScanGate.Stage.HOLD, shifted.stage());
      assertEquals(0, shifted.heldMs());
      assertEquals(60, first.corners()[0].x - shifted.corners()[0].x, 3);
      assertEquals(0, gate.inspect(moved, 1100).heldMs());
      var lost = gate.inspect(p.keep(Mat.zeros(640, 480, CvType.CV_8U)), 1260);
      assertEquals(ScanGate.Stage.DARK, lost.stage());
      assertNull(lost.corners());
      assertEquals(0, gate.inspect(page, 1420).heldMs());
      assertEquals(ScanGate.Stage.HOLD, gate.inspect(page, 1750).stage());
      var shot = gate.inspect(page, 1920);
      assertEquals(ScanGate.Stage.PROCESSING, shot.stage());
      assertNotNull(shot.corners());
      // No positive save receipt yet. The same page must be eligible for another attempt.
      assertEquals(ScanGate.Stage.HOLD, gate.inspect(page, 2080).stage());
    }
  }

  @Test
  public void guideCannotAdvanceBeyondConfirmedTime() {
    var instr = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation();
    instr.runOnMainSync(() -> {
      var context = instr.getTargetContext();
      ScanGuide guide = new ScanGuide(context, new androidx.camera.view.PreviewView(context));
      Point[] q = { new Point(1, 1), new Point(100, 1), new Point(100, 150), new Point(1, 150) };
      long now = android.os.SystemClock.elapsedRealtime();
      for (var stage : new ScanGate.Stage[] {
        ScanGate.Stage.HOLD,
        ScanGate.Stage.TRACKING,
        ScanGate.Stage.HOLD,
      }) {
        guide.show(new ScanGate.Reading(stage, q, 160), new Matrix(), now);
        assertEquals(.5f, guide.progress(now + 500), .001f);
      }
      guide.show(new ScanGate.Reading(ScanGate.Stage.PROCESSING), new Matrix(), now);
      assertEquals(1f, guide.progress(now + 500), .001f);
      guide.show(new ScanGate.Reading(ScanGate.Stage.HOLD, q, 160), new Matrix(), now - 700);
      assertEquals(0f, guide.progress(now + 500), .001f);
    });
  }

  @Test
  public void projectThroughSensorRotationPaddingAndMirror() {
    Point[] corners = { new Point(20, 35), new Point(300, 45), new Point(285, 195), new Point(10, 210) };
    Matrix buffer = new Matrix();
    buffer.setScale(.5f, .5f);
    buffer.postTranslate(-20, -10);
    // Sensor crop (40,20)-(680,500) is rotated into a 480x800 portrait view.
    Matrix view = new Matrix();
    view.setRotate(90);
    view.postTranslate(500, 40);
    assertArrayEquals(
      new float[] { 410, 120, 390, 680, 90, 650, 60, 100 },
      ScanGuide.project(corners, buffer, view),
      .01f
    );
    view.postScale(-1, 1, 240, 400);
    assertArrayEquals(
      new float[] { 70, 120, 90, 680, 390, 650, 420, 100 },
      ScanGuide.project(corners, buffer, view),
      .01f
    );
    assertNull(ScanGuide.project(corners, buffer, null));
    buffer.setScale(0, 0);
    assertNull(ScanGuide.project(corners, buffer, view));
  }

  @Test
  public void onlyUseAnActualFoldAtTheMargin() {
    try (Vision.Pool p = new Vision.Pool()) {
      Mat image = p.keep(new Mat(540, 720, CvType.CV_8U, Scalar.all(50)));
      Imgproc.rectangle(image, new Point(70, 85), new Point(630, 539), Scalar.all(220), -1);
      assertNull(Vision.outline(image));
      Imgproc.line(image, new Point(70, 425), new Point(630, 445), Scalar.all(125), 6);
      Point[] corners = Vision.outline(image);
      assertNotNull(corners);
      assertEquals(445, corners[2].y, 18);
      assertEquals(425, corners[3].y, 18);
    }
  }

  @Test
  public void eitherLeafAgainstLightBackgroundInAllRotations() {
    try (Vision.Pool p = new Vision.Pool()) {
      Mat image = p.keep(new Mat(800, 600, CvType.CV_8U, Scalar.all(190)));
      Imgproc.fillPoly(
        image,
        List.of(
          p.keep(
            new MatOfPoint(
              new Point(0, 120),
              new Point(145, 135),
              new Point(520, 65),
              new Point(565, 640),
              new Point(0, 700)
            )
          )
        ),
        Scalar.all(222)
      );
      for (int y = 180; y < 620; y += 36) Imgproc.putText(
        image,
        "Handwriting",
        new Point(199, y),
        Imgproc.FONT_HERSHEY_SIMPLEX,
        .86,
        Scalar.all(62),
        2
      );
      Imgproc.ellipse(image, new Point(315, 680), new Size(30, 47), -16, 0, 360, Scalar.all(108), -1);
      for (int flip = 0; flip < 2; flip++) {
        if (flip > 0) Core.flip(image, image, 1);
        for (int k = 0; k < 4; k++) {
          Mat rotated = Vision.turn(image, k, p);
          Point[] corners = Vision.outline(rotated);
          String id = "mirror " + flip + " rotation " + k;
          assertNotNull(id, corners);
          double[] expected = Vision.normalized(corners, rotated.cols(), rotated.rows(), k * 90);
          assertEquals(id, flip == 0 ? 145 : 79, expected[0] * 600, 20);
          assertEquals(id, flip == 0 ? 520 : 454, expected[2] * 600, 20);
          assertEquals(id, ScanGate.Stage.HOLD, new ScanGate().inspect(rotated, 0).stage());
        }
      }
      // The outside edge is lost too. A crease alone cannot authorize a scan.
      Mat clipped = p.keep(image.colRange(100, 600));
      assertNull(Vision.outline(clipped));
    }
  }

  @Test
  public void clippedSideAndObstruction() {
    try (Vision.Pool p = new Vision.Pool()) {
      Mat cropped = frame(p, -60, 30, 225, 50);
      assertEquals(ScanGate.Stage.LEFT, new ScanGate().inspect(cropped, 0).stage());
      assertEquals(ScanGate.Stage.TOP, Scanner.displayEdge(ScanGate.Stage.LEFT, 90, false));
      assertEquals(ScanGate.Stage.RIGHT, Scanner.displayEdge(ScanGate.Stage.LEFT, 0, true));
      Mat page = frame(p, 70, 30, 225, 50);
      Imgproc.rectangle(page, new Point(200, 400), new Point(270, 598), Scalar.all(70), -1);
      assertEquals(ScanGate.Stage.BLOCKED, new ScanGate().inspect(page, 0).stage());
    }
  }

  @Test
  public void landscapeNeedsPositiveFoldEvidence() {
    try (Vision.Pool p = new Vision.Pool()) {
      Mat sheet = p.keep(new Mat(480, 680, CvType.CV_8UC3, Scalar.all(210)));
      assertNull(Vision.seam(sheet, p));
      Imgproc.rectangle(sheet, new Point(80, 110), new Point(340, 370), Scalar.all(20), 4);
      Imgproc.arrowedLine(sheet, new Point(350, 250), new Point(480, 250), Scalar.all(10), 3);
      assertNull(Vision.seam(sheet, p));
      sheet.setTo(Scalar.all(210));
      Imgproc.line(sheet, new Point(325, 0), new Point(351, 479), Scalar.all(206), 12);
      assertNull(Vision.seam(sheet, p));
      Imgproc.line(sheet, new Point(325, 0), new Point(351, 479), Scalar.all(155), 12);
      Vision.Fold cut = Vision.seam(sheet, p);
      assertNotNull(cut);
      assertEquals(325, cut.top(), 7);
      assertEquals(351, cut.bottom(), 7);
    }
  }

  @Test
  public void singleSheetAndDiagramStayWhole() throws Exception {
    var context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().getTargetContext();
    org.junit.Assume.assumeTrue(context.getPackageName().endsWith(".uitest"));
    var vision = new Vision(context);
    try (Vision.Pool p = new Vision.Pool()) {
      Mat diagram = p.keep(new Mat(600, 800, CvType.CV_8U, Scalar.all(55)));
      Imgproc.rectangle(diagram, new Point(61, 60), new Point(739, 540), Scalar.all(230), -1);
      Imgproc.rectangle(diagram, new Point(120, 140), new Point(400, 360), Scalar.all(50), 4);
      Imgproc.arrowedLine(diagram, new Point(412, 250), new Point(550, 250), Scalar.all(50), 3);
      Imgproc.circle(diagram, new Point(620, 250), 60, Scalar.all(50), 3);
      var file = java.io.File.createTempFile("sheet", ".png", context.getCacheDir());
      try {
        for (Mat image : new Mat[] { diagram, frame(p, 70, 30, 220, 50) })
          for (int k = 0; k < 4; k++) {
            Mat rotated = Vision.turn(image, k, p);
            assertTrue(org.opencv.imgcodecs.Imgcodecs.imwrite(file.getPath(), rotated));
            ScanGate gate = new ScanGate();
            var reading = gate.inspect(rotated, 0);
            assertEquals(ScanGate.Stage.HOLD, reading.stage());
            var expected = Vision.normalized(reading.corners(), rotated.width(), rotated.height(), 0);
            var pages = vision.prepare(file, false, expected);
            assertEquals(1, pages.size());
            assertTrue(new java.io.File(context.getCacheDir(), pages.get(0)).delete());
          }
      } finally {
        file.delete();
      }
    }
  }

  @Test
  public void rotatedPageIsNotANewScan() {
    try (Vision.Pool p = new Vision.Pool()) {
      Mat page = frame(p, 70, 35, 225, 50);
      ScanGate gate = new ScanGate();
      gate.inspect(page, 0);
      gate.inspect(page, 170);
      gate.reset();
      assertEquals(0, gate.inspect(page, 340).heldMs());
      gate.inspect(page, 510);
      assertEquals(ScanGate.Stage.PROCESSING, gate.inspect(page, 680).stage());
      gate.saved(680);
      for (int k = 1; k <= 3; k++) assertEquals(
        ScanGate.Stage.DUPLICATE,
        gate.inspect(Vision.turn(page, k, p), 680 + ScanGate.PAGE_TURN_MS + k * 170).stage()
      );
      double[] bounds = Vision.normalized(Vision.outline(page), 480, 640, 90);
      double[] actual = Vision.normalized(Vision.outline(Vision.turn(page, 3, p)), 640, 480, 0);
      assertTrue(Vision.matches(bounds, actual));
      actual[2] -= .35;
      assertFalse(Vision.matches(bounds, actual));
    }
  }
  @Test public void exposureDeadlineStopsAtArrival() {
    var delivered = new Scanner.ExposureDeadline();
    assertTrue(delivered.arrive());
    assertFalse("processing cannot expire an arrived JPEG", delivered.expire());
    assertFalse(delivered.arrive());
    var timedOut = new Scanner.ExposureDeadline();
    assertTrue(timedOut.expire());
    assertFalse("late frame cannot claim an expired shot", timedOut.arrive());
  }

  @Test public void coldStartPrunesIncompleteCapturedJpegOnly() throws Exception {
    var ctx = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().getTargetContext();
    java.io.File directory = java.nio.file.Files.createTempDirectory(ctx.getCacheDir().toPath(), "pruning").toFile();
    java.io.File incomplete = new java.io.File(directory, java.util.UUID.randomUUID() + ".jpg.tmp");
    java.io.File retained = new java.io.File(directory, java.util.UUID.randomUUID() + ".jpg");
    java.io.File staged = new java.io.File(directory, java.util.UUID.randomUUID() + ".png");
    java.io.File other = new java.io.File(directory, "other.jpg.tmp");
    try {
      for (var f : java.util.List.of(incomplete, retained, staged, other)) assertTrue(f.createNewFile());
      ArchiveModule.pruneMedia(directory, java.util.Set.of(retained.getName(), staged.getName()));
      assertFalse(incomplete.exists());
      assertTrue(retained.exists());
      assertTrue(staged.exists());
      assertTrue(other.exists());
    } finally {
      for (var f : java.util.List.of(incomplete, retained, staged, other)) f.delete();
      directory.delete();
    }
  }
}
