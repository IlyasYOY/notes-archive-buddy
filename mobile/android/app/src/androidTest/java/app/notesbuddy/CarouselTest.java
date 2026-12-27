package app.notesbuddy;

import static org.junit.Assert.*;

import android.graphics.Point;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.uiautomator.*;
import org.junit.*;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class CarouselTest extends Sandbox {

  @Before
  public void setup() throws Exception {
    begin();
  }

  @After
  public void teardown() throws Exception {
    end();
  }

  void shelf() throws Exception {
    String[] colors = { "#335d53", "#985844", "#776484", "#a67336" };
    String[] titles = { "BuJo", "Испанский", "Работа", "Идеи" };
    for (int i = 0; i < titles.length; i++) {
      String prefix = "b-" + i + ".";
      edit(prefix + "name", titles[i]);
      edit(prefix + "color", colors[i]);
      edit(prefix + "prompt", "");
      edit(prefix + "cover", "");
    }
    archive(3, 0, true, true);
    open(true);
    find("card-stack");
    flip(-1);
    find("card-b-0");
  }

  void organize(String k) {
    Point p = find("card-b-" + k).getVisibleCenter();
    swipe(p.x, p.y, p.x, p.y, 690);
    find("organizer");
    pause(500);
  }

  void reorder(String a, String b) {
    Point p = find("drag-b-" + a).getVisibleCenter(),
      q = find("drag-b-" + b).getVisibleCenter();
    swipe(p.x, p.y, q.x, q.y, filming ? 950 : 480);
    pause(650);
    assertTrue(find("drag-b-" + a).getVisibleCenter().x > find("drag-b-" + b).getVisibleCenter().x);
  }

  @Test
  public void empty() throws Exception {
    open(true);
    find("card-add-end");
    photo("empty");
    click("Создать тетрадь");
    var field = phone.wait(Until.findObject(By.clazz("android.widget.EditText")), 5000);
    assertNotNull(field);
    field.setText("Journal");
    click("Сохранить");
    label("Journal");
    photo("single");
    flip(1);
    tap("card-add-start");
    tap("action-back");
    find("card-add-start");
    flip(-1);
    click("Journal");
    find("action-edit");
    back();
    flip(-1);
    find("card-add-end");
    assertFalse(phone.hasObject(By.desc("Последние сканы")));
  }

  @Test
  public void edges() throws Exception {
    shelf();
    photo("first");
    drag("carousel", .08f, 0);
    SystemClock.sleep(300);
    find("card-b-0");
    flip(1);
    find("card-stack");
    flip(1);
    photo("create");
    tap("card-add-start");
    tap("action-back");
    find("card-add-start");
    flip(-1);
    find("card-stack");
    for (int i = 0; i < 4; i++) {
      flip(-1);
      find("card-b-" + i);
    }
    flip(-1);
    find("card-recent");
    photo("recent");
    flip(-1);
    tap("card-add-end");
    tap("action-back");
    find("card-add-end");
    flip(1);
    tap("card-recent");
    find("deck-top");
    back();
    find("card-recent");
  }

  @Test
  public void seedRestart() throws Exception {
    shelf();
    organize("0");
    photo("grid");
    tap("favorite-b-0");
    tap("favorite-b-1");
    photo("stars");
    reorder("0", "1");
    reorder("2", "3");
    photo("order");
    back();
    find("card-b-0");
    flip(1);
    find("card-b-1");
    photo("favorite");
    flip(-1);
    find("card-b-0");
    assertTrue(calls.isEmpty());
  }

  @Test
  public void afterRestart() throws Exception {
    open(true);
    find("card-stack");
    flip(-1);
    find("card-b-1");
    photo("relaunch");
    for (int i : new int[] { 0, 3, 2 }) {
      flip(-1);
      find("card-b-" + i);
    }
    organize("2");
    assertTrue(find("favorite-b-0").isSelected());
    tap("favorite-b-0");
    // On a two-column display the last ordinary book is now below the fold.
    if (!phone.hasObject(By.res("favorite-b-0"))) {
      var bounds = find("organizer").getVisibleBounds();
      int x = bounds.centerX();
      swipe(x, bounds.bottom - 80, x, bounds.centerY(), 400);
      pause(420);
    }
    assertFalse(find("favorite-b-0").isSelected());
    back();
    find("card-b-2");
    flip(-1);
    find("card-b-0");
  }

  @Test
  public void renamedAndRestored() throws Exception {
    shelf();
    organize("0");
    tap("favorite-b-1");
    back();
    flip(1);
    tap("card-b-1");
    tap("action-edit");
    var field = phone.wait(Until.findObject(By.clazz("android.widget.EditText")), 5000);
    assertNotNull(field);
    field.setText("Viajes");
    click("Сохранить");
    back();
    label("Viajes");
    tap("card-b-1");
    tap("action-edit");
    tap("trash-book");
    tap("android:id/button1");
    find("card-b-0");
    tap("action-settings");
    tap("open-trash");
    tap("restore-b-1");
    back();
    back();
    label("Viajes");
    organize("1");
    assertTrue(find("favorite-b-1").isSelected());
    back();
    phone.setOrientationLeft();
    waitUntil("rotated", () -> phone.getDisplayWidth() > phone.getDisplayHeight(), 5000);
    SystemClock.sleep(700);
    label("Viajes");
    photo("landscape");
    flip(-1);
    find("card-b-0");
    phone.setOrientationNatural();
    waitUntil("portrait", () -> phone.getDisplayWidth() < phone.getDisplayHeight(), 5000);
    find("card-b-0");
    assertTrue(calls.isEmpty());
  }

  @Test
  public void recent() throws Exception {
    archive(2, 1, false, true);
    open(true);
    flip(-1);
    flip(-1);
    photo("blue");
    tap("card-recent");
    tap("filter-done");
    assertTrue(phone.wait(Until.hasObject(By.text("Здесь пока пусто")), 3000));
    tap("filter-done");
    tap("filter-pending");
    photo("sheets");
    hold("deck-top");
    photo("select");
    tap("action-move");
    photo("move");
    assertFalse(phone.hasObject(By.desc("Последние сканы")));
    click("Полевые заметки");
    find("deck-top");
    back();
    find("card-recent");
    flip(1);
    find("card-b-notes");
    flip(1);
    find("card-add-start");
    photo("sorted");
    flip(-1);
    flip(-1);
    tap("card-recent");
    assertTrue(find("filter-pending").isSelected());
    hold("deck-top");
    find("choice-p-1");
    find("choice-p-2");
    tap("selection-close");
    drag("deck-top", -.61f, 0);
    waitUntil("one left", () -> count("SELECT count(*) FROM targets WHERE trashed>0") == 1, 5000);
    drag("deck-top", -.61f, 0);
    find("card-b-notes");
    flip(-1);
    find("card-add-end");
    tap("action-settings");
    tap("open-trash");
    tap("deck-top");
    tap("action-restore");
    back();
    find("open-trash");
    back();
    flip(1);
    find("card-recent");
    assertTrue(calls.isEmpty());
  }

  @Test
  public void paperLayers() throws Exception {
    archive(3, 0, false, true);
    open(true);
    for (int i = 1; i <= 3; ++i) {
      find("card-stack");
      label("Стопка");
      photo("stack" + (4 - i));
      flip(-1);
      find("card-recent");
      label("Последние сканы");
      photo("recent" + (4 - i));
      flip(1);
      tap("card-stack");
      assertTrue(phone.wait(Until.hasObject(By.res("deck-top").descStartsWith("Лист " + i + ",")), 4000));
      drag("deck-top", -.66f, 0);
      waitForTrash(i);
      if (i < 3) back();
    }
    find("card-add-end");
    assertFalse(phone.hasObject(By.res("card-stack")));
    assertFalse(phone.hasObject(By.res("card-recent")));
    photo("empty");
    assertTrue(calls.isEmpty());
  }

  void waitForTrash(int expected) {
    waitUntil("trash", () -> count("SELECT count(*) FROM targets WHERE trashed>0") == expected, 5000);
  }

  @Test
  public void paperReturn() throws Exception {
    archive(10, 0, false, true);
    open(true);
    photo("start");
    tap("card-stack");
    drag("deck-top", 0, .58f);
    assertTrue(phone.wait(Until.hasObject(By.res("deck-top").descStartsWith("Лист 2,")), 4000));
    back();
    find("card-stack");
    photo("second");
    flip(-1);
    find("card-recent");
    photo("first");
    flip(1);
    tap("card-stack");
    assertTrue(find("deck-top").getContentDescription().startsWith("Лист 2,"));
    photo("opened");
    tap("deck-top");
    tap("action-rotate");
    waitUntil("rotated", () -> store.read().contains("p-2.turns"), 5000);
    back();
    find("deck-top");
    back();
    find("card-stack");
    photo("wide");
    tap("card-stack");
    assertTrue(find("deck-top").getContentDescription().startsWith("Лист 2,"));
    photo("openedWide");
    assertTrue(calls.isEmpty());
  }
}
