package app.notesbuddy;

import static org.junit.Assert.*;

import androidx.test.platform.app.InstrumentationRegistry;
import java.io.*;
import java.util.*;
import java.util.zip.*;
import org.junit.*;
import org.opencv.core.*;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

/** Optional offline benchmark. No paths, annotations or images are sent to the scanner. */
public class BoundaryReplayTest {

  @Test
  public void measure() throws Exception {
    Assume.assumeTrue("true".equals(InstrumentationRegistry.getArguments().getString("bounds")));
    var ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
    assertTrue(ctx.getPackageName().endsWith(".uitest"));
    File cache = ctx.getCacheDir();
    boolean hold = "true".equals(InstrumentationRegistry.getArguments().getString("hold"));
    Vision vision = new Vision(ctx);
    ScanGate gate = new ScanGate();
    String sequence = "";
    try (
      ZipFile zip = new ZipFile(new File(cache, "frames.zip"));
      PrintWriter output = new PrintWriter(new File(cache, "bounds.tsv"))
    ) {
      for (var entry : Collections.list(zip.entries())) {
        String id = entry.getName();
        if (!id.matches("[a-z0-9]+_[0-9]+[.]jpg") || entry.getSize() > 4000000) throw new IOException(
          "Invalid test frame"
        );
        String group = id.split("_")[0];
        if (!sequence.equals(group)) {
          gate = new ScanGate();
          sequence = group;
        }
        try (Vision.Pool pool = new Vision.Pool(); InputStream input = zip.getInputStream(entry)) {
          byte[] bytes = new byte[(int) entry.getSize()];
          new DataInputStream(input).readFully(bytes);
          Mat gray = pool.keep(
            Imgcodecs.imdecode(pool.keep(new MatOfByte(bytes)), Imgcodecs.IMREAD_GRAYSCALE)
          );
          assertFalse(gray.empty());
          long now = Long.parseLong(id.split("_")[1].split("[.]")[0]);
          long start = System.nanoTime();
          var reading = gate.inspect(gray, now);
          double millis = (System.nanoTime() - start) / 1e6;
          if (hold) {
            long held = reading.heldMs();
            output.printf(
              Locale.ROOT,
              "%s\t%s\t%.2f\t%d\t%s%n",
              id,
              reading.stage(),
              millis,
              held,
              reading.restart() == null ? "-" : reading.restart()
            );
            if (reading.stage() == ScanGate.Stage.PROCESSING) gate.saved(now);
            continue;
          }
          Point[] quad = reading.corners();
          int pages = 0;
          if (reading.stage() == ScanGate.Stage.PROCESSING) {
            quad = Vision.outline(gray);
            if (!group.startsWith("v")) {
              File original = File.createTempFile("replay", ".jpg", cache);
              try {
                try (var out = new FileOutputStream(original)) {
                  out.write(bytes);
                }
                if (quad != null) {
                  var result = vision.prepare(
                    original,
                    false,
                    -1,
                    -1,
                    false,
                    Vision.normalized(quad, gray.width(), gray.height(), 0)
                  );
                  pages = result.size();
                  for (String file : result) assertTrue(new File(cache, file).delete());
                  gate.saved(now);
                }
              } catch (IOException e) {
                pages = -1;
              } finally {
                assertTrue(original.delete());
              }
            }
          }
          output.printf(Locale.ROOT, "%s\t%s\t%.2f\t%d", id, reading.stage(), millis, pages);
          if (quad != null) for (Point pt : quad)
            output.printf(Locale.ROOT, "\t%.5f\t%.5f", pt.x / gray.cols(), pt.y / gray.rows());
          output.println();
        }
      }
      assertFalse(output.checkError());
    }
  }
}
