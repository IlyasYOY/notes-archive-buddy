package app.notesbuddy;

import static org.junit.Assert.*;

import android.graphics.Bitmap;
import androidx.exifinterface.media.ExifInterface;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.*;
import java.nio.file.Files;
import java.util.UUID;
import org.json.*;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class ImageRatiosTest {

  private static void image(
    File target,
    int width,
    int height,
    Bitmap.CompressFormat format
  ) throws IOException {
    Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
    try (var out = new FileOutputStream(target)) {
      assertTrue(bitmap.compress(format, 100, out));
    } finally {
      bitmap.recycle();
    }
  }

  @Test
  public void dimensionsAreUprightReadOnlyAndBounded() throws Exception {
    var context =
      InstrumentationRegistry.getInstrumentation().getTargetContext();
    assertEquals("app.notesbuddy.uitest", context.getPackageName());
    try (Store store = new Store(context)) {
      File portrait = store.file(UUID.randomUUID() + ".png");
      File landscape = store.file(UUID.randomUUID() + ".jpg");
      File corrupt = store.file(UUID.randomUUID() + ".jpg");
      try {
        image(portrait, 80, 160, Bitmap.CompressFormat.PNG);
        image(landscape, 160, 100, Bitmap.CompressFormat.JPEG);
        assertTrue(corrupt.createNewFile());
        var requested = new JSONArray()
          .put(portrait.getName())
          .put(landscape.getName())
          .put(corrupt.getName())
          .put("../../../private.jpg")
          .put(UUID.randomUUID() + ".jpg")
          .put(portrait.getName())
          .put(1)
          .put(JSONObject.NULL);
        var ratios = ArchiveModule.imageRatios(store, requested.toString());
        assertEquals(2, ratios.length());
        assertEquals(.5, ratios.getDouble(portrait.getName()), 1e-8);
        assertEquals(1.6, ratios.getDouble(landscape.getName()), 1e-8);
        var exif = new ExifInterface(landscape);
        exif.setAttribute(
          ExifInterface.TAG_ORIENTATION,
          String.valueOf(ExifInterface.ORIENTATION_ROTATE_90)
        );
        exif.saveAttributes();
        byte[] before = Files.readAllBytes(landscape.toPath());
        ratios = ArchiveModule.imageRatios(store, requested.toString());
        assertEquals(.625, ratios.getDouble(landscape.getName()), 1e-8);
        assertArrayEquals(before, Files.readAllBytes(landscape.toPath()));
        // No stale result even when a restored media file changes in place.
        image(landscape, 120, 120, Bitmap.CompressFormat.JPEG);
        assertEquals(
          1.,
          ArchiveModule.imageRatios(store, requested.toString()).getDouble(
            landscape.getName()
          ),
          1e-8
        );
        assertEquals(0, ArchiveModule.imageRatios(store, "[]").length());
        var oversized = new JSONArray();
        for (int i = 0; i <= 256; i++) oversized.put(portrait.getName());
        assertThrows(IllegalArgumentException.class, () ->
          ArchiveModule.imageRatios(store, oversized.toString())
        );
      } finally {
        portrait.delete();
        landscape.delete();
        corrupt.delete();
      }
    }
  }
}
