package app.notesbuddy;

import static org.junit.Assert.*;

import android.content.Context;
import android.net.Uri;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.*;
import java.util.*;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class RetentionTest {

  final Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
  Store store;
  final long start = System.currentTimeMillis();
  final JSONArray names = new JSONArray(),
    edits = new JSONArray(),
    targets = new JSONArray();

  String filename() throws Exception {
    String name = UUID.randomUUID() + ".png";
    try (var out = new FileOutputStream(store.file(name))) {
      out.write(10);
    }
    names.put(name);
    return name;
  }

  void edit(String key, Object value) throws Exception {
    edits.put(
      new JSONObject()
        .put("id", "e-" + edits.length())
        .put("parents", new JSONArray())
        .put("key", key)
        .put("value", value)
    );
  }

  @Before
  public void prepare() throws Exception {
    assertTrue(context.getPackageName().endsWith(".uitest"));
    store = new Store(context);
    edit("f-test.original", filename());
    edit("f-test.active", new JSONArray().put("p-left").put("p-right"));
    for (String page : List.of("p-left", "p-right")) {
      String image = filename();
      edit(page + ".frame", "f-test");
      edit(page + ".image", image);
      edit(page + ".answer", page + " notes");
      boolean left = page.equals("p-left");
      targets.put(
        new JSONArray()
          .put(page)
          .put("scan-" + page)
          .put(image)
          .put(left ? 0 : 1)
          .put(1)
          .put(left ? start : 0)
      );
    }
    store.save(new JSONObject().put("version", 1).put("edits", edits).toString(), names);
  }

  String v2() throws Exception {
    return new JSONObject().put("version", 2).put("edits", edits).put("removed", new JSONArray()).toString();
  }

  @After
  public void finish() throws Exception {
    if (store == null) return;
    store.db.execSQL("DROP TRIGGER IF EXISTS fail_migration");
    for (int n = 0; n < names.length(); n++) store.file(names.getString(n)).delete();
    store.db.delete("targets", null, null);
    store.db.delete("trashed_books", null, null);
    store.db.delete("library", null, null);
    store.close();
  }

  @Test
  public void interruptedMigrationAndRevisionGuard() throws Exception {
    String old = store.read();
    long rev = store.revision();
    try {
      store.db.execSQL(
        "CREATE TRIGGER fail_migration BEFORE INSERT ON targets BEGIN SELECT RAISE(ABORT,'test'); END"
      );
      store.commit(rev, v2(), names, targets, "", true);
      fail("Fault not injected");
    } catch (android.database.sqlite.SQLiteException expected) {
      assertEquals(old, store.read());
      assertEquals(rev, store.revision());
    } finally {
      store.db.execSQL("DROP TRIGGER IF EXISTS fail_migration");
    }
    assertEquals(rev + 1, store.commit(rev, v2(), names, targets, "", true));
    assertEquals(-1, store.commit(rev, old, names, targets, "", true));
    assertEquals(2, new JSONObject(store.read()).getInt("version"));
  }

  @Test
  public void wholeBookAndEmptyBookHaveIndependentDeadlines() throws Exception {
    edit("b-full.name", "Old notes");
    edit("b-full.cover", "p-left");
    edit("b-full.bin", new JSONArray().put("p-left"));
    edit("p-left.book", "b-full");
    edit("b-blank.name", "Blank");
    edit("b-blank.bin", new JSONArray());
    var doc = new JSONObject(v2()).put("version", 3);
    targets.put(new JSONArray().put("b-full").put(start));
    targets.put(new JSONArray().put("b-blank").put(start + 99));
    store.commit(store.revision(), doc.toString(), names, targets, "", true);
    assertEquals(start, Expiry.nextExpiryStart(store));
    assertFalse(Expiry.purge(store, start + Expiry.RETENTION - 1, false));
    assertTrue(Expiry.purge(store, start + Expiry.RETENTION, false));
    assertFalse(store.read().contains("Old notes"));
    assertTrue(store.read().contains("Blank"));
    assertTrue(store.file(names.getString(0)).isFile());
    assertFalse(store.file(names.getString(1)).exists());
    assertTrue(store.file(names.getString(2)).isFile());
    assertEquals(start + 99, Expiry.nextExpiryStart(store));
    assertTrue(Expiry.purge(store, start + 99 + Expiry.RETENTION, false));
    assertFalse(store.read().contains("Blank"));
    assertEquals(0, Expiry.nextExpiryStart(store));
    assertTrue(store.read().contains("p-right notes"));
  }

  @Test
  public void thirtyDaysKeepsOtherSide() throws Exception {
    // Feed controlled time to exactly the same cleaner as WorkManager.
    long now = System.currentTimeMillis();
    targets.getJSONArray(0).put(5, now);
    long rev = store.commit(store.revision(), v2(), names, targets, "", true);
    assertFalse(Expiry.purge(store, now + Expiry.RETENTION - 1, false));
    for (int n = 0; n < 3; n++) assertTrue(store.file(names.getString(n)).isFile());
    assertTrue(Expiry.purge(store, now + Expiry.RETENTION, false));
    assertEquals(rev + 1, store.revision());
    assertTrue(store.file(names.getString(0)).isFile());
    assertFalse(store.file(names.getString(1)).exists());
    assertTrue(store.file(names.getString(2)).isFile());
    assertFalse(store.read().contains("p-left notes"));
    assertTrue(store.read().contains("p-right notes"));
    assertFalse(Expiry.purge(store, now + Expiry.RETENTION, false));
    store.db.execSQL("UPDATE targets SET trashed=1,active=0");
    assertTrue(Expiry.purge(store, now, true));
    assertFalse(store.file(names.getString(0)).exists());
    assertFalse(store.file(names.getString(2)).exists());
    assertEquals(0, new JSONObject(store.read()).getJSONArray("edits").length());
    assertEquals(3, new JSONObject(store.read()).getJSONArray("removed").length());
  }
}
