package app.notesbuddy;

import static org.junit.Assert.*;

import android.app.Notification;
import android.app.NotificationManager;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.uiautomator.*;
import org.junit.*;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class LanguageTest extends Sandbox {

  @Before
  public void setup() throws Exception {
    begin();
  }

  @After
  public void teardown() throws Exception {
    end();
  }

  private void locales(String tags) {
    instr.runOnMainSync(() -> {
      RecognitionService.testLocales = android.os.LocaleList.forLanguageTags(tags);
      ((Buddy) context.getApplicationContext()).onConfigurationChanged(context.getResources().getConfiguration());
    });
  }

  private void notice(String title, String stop, String progress) {
    var notice = RecognitionService.notification(context, 5, 2);
    assertEquals(title, notice.extras.getString(Notification.EXTRA_TITLE));
    assertEquals(progress, notice.extras.getString(Notification.EXTRA_TEXT));
    assertEquals(stop, notice.actions[0].title.toString());
    var manager = context.getSystemService(NotificationManager.class);
    assertEquals(title, manager.getNotificationChannel(RecognitionService.CHANNEL).getName());
  }

  @Test
  public void seedRestart() throws Exception {
    archive(6, 4, true);
    open(true);
    String original = store.read();
    photo("library-ru");
    tap("action-settings");
    assertTrue(phone.wait(Until.hasObject(By.text("Настройки")), 4500));
    assertFalse(phone.hasObject(By.res("language-system")));
    tap("choose-effort");
    tap("effort-high");
    var form = new UiScrollable(new UiSelector().scrollable(true));
    assertTrue(form.scrollTextIntoView("Резервные копии"));
    var language = find("choose-language").getVisibleBounds();
    assertTrue(find("save-settings").getVisibleBounds().bottom < language.top);
    assertTrue(language.bottom < phone.findObject(By.text("Резервные копии")).getVisibleBounds().top);
    assertEquals("Язык, Системный", find("choose-language").getContentDescription());
    photo("settings-system");
    locales("de-DE,fr-FR");
    assertTrue(phone.wait(Until.hasObject(By.text("Settings")), 4500));
    notice("Recognition", "Stop", "Processed 2 of 5");
    locales("de-DE,ru-KZ,en-US");
    assertTrue(phone.wait(Until.hasObject(By.text("Настройки")), 4500));
    int headerY = find("action-back").getVisibleCenter().y;
    tap("choose-language");
    checkSystemBars(headerY, true);
    assertTrue(find("language-system").isSelected());
    assertEquals("English", find("language-en").getContentDescription());
    assertEquals("Русский", find("language-ru").getContentDescription());
    photo("language-menu");
    tap("language-ru");
    locales("en-GB,ru");
    assertEquals("Язык, Русский", find("choose-language").getContentDescription());
    assertTrue(phone.hasObject(By.text("Настройки")));
    photo("settings-ru");
    notice("Распознавание", "Остановить", "Обработано 2 из 5");
    var manager = context.getSystemService(NotificationManager.class);
    manager.notify(RecognitionService.NOTICE, RecognitionService.notification(context, 5, 2));
    waitUntil("Russian notification", () -> manager.getActiveNotifications().length == 1, 3000);
    locales("ru-RU");
    tap("choose-language");
    assertTrue(find("language-ru").isSelected());
    tap("language-en");
    assertTrue(phone.wait(Until.hasObject(By.text("Settings")), 4500));
    checkSystemBars(headerY, false);
    assertEquals("Language, English", find("choose-language").getContentDescription());
    waitUntil("Updated active notification", () -> {
      var current = manager.getActiveNotifications();
      if (current.length != 1) return false;
      var notice = current[0].getNotification();
      return "Recognition".equals(notice.extras.getString(Notification.EXTRA_TITLE)) &&
        "Processed 2 of 5".equals(notice.extras.getString(Notification.EXTRA_TEXT)) &&
        "Stop".contentEquals(notice.actions[0].title);
    }, 4000);
    manager.cancel(RecognitionService.NOTICE);
    notice("Recognition", "Stop", "Processed 2 of 5");
    form.scrollToBeginning(5);
    assertTrue(find("choose-effort").getContentDescription().contains("High"));
    back();
    find("card-stack");
    photo("library-en");
    assertEquals(original, store.read());
    assertTrue(calls.isEmpty());
  }

  @Test
  public void afterRestart() throws Exception {
    notice("Recognition", "Stop", "Processed 2 of 5");
    open(true);
    String original = store.read();
    assertEquals("Settings", find("action-settings").getContentDescription());
    tap("action-settings");
    scrollToSetting("choose-language");
    assertEquals("Language, English", find("choose-language").getContentDescription());
    photo("settings-en");
    tap("choose-language");
    assertTrue(find("language-en").isSelected());
    back();
    assertEquals("Language, English", find("choose-language").getContentDescription());
    tap("choose-language");
    tap("language-ru");
    assertTrue(phone.wait(Until.hasObject(By.text("Настройки")), 4500));
    locales("es,en-GB,ru");
    tap("choose-language");
    tap("language-system");
    assertTrue(phone.wait(Until.hasObject(By.text("Settings")), 4500));
    assertEquals("Language, System", find("choose-language").getContentDescription());
    locales("ru-UA");
    assertTrue(phone.wait(Until.hasObject(By.text("Настройки")), 4500));
    back();
    assertEquals("Настройки", find("action-settings").getContentDescription());
    assertEquals(original, store.read());
    assertTrue(calls.isEmpty());
  }
}
