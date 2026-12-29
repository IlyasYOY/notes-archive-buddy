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
    assertTrue(find("language-system").isChecked());
    assertTrue(phone.wait(Until.hasObject(By.text("Настройки")), 4500));
    photo("settings-system");
    locales("de-DE,fr-FR");
    assertTrue(phone.wait(Until.hasObject(By.text("Settings")), 4500));
    notice("Recognition", "Stop", "Processed 2 of 5");
    locales("de-DE,ru-KZ,en-US");
    assertTrue(phone.wait(Until.hasObject(By.text("Настройки")), 4500));
    tap("language-ru");
    locales("en-GB,ru");
    assertTrue(find("language-ru").isChecked());
    assertTrue(phone.hasObject(By.text("Настройки")));
    photo("settings-ru");
    notice("Распознавание", "Остановить", "Обработано 2 из 5");
    var manager = context.getSystemService(NotificationManager.class);
    manager.notify(RecognitionService.NOTICE, RecognitionService.notification(context, 5, 2));
    waitUntil("Russian notification", () -> manager.getActiveNotifications().length == 1, 3000);
    tap("choose-effort");
    tap("effort-high");
    locales("ru-RU");
    tap("language-en");
    assertTrue(phone.wait(Until.hasObject(By.text("Settings")), 4500));
    assertTrue(find("choose-effort").getContentDescription().contains("High"));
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
    assertTrue(find("language-en").isChecked());
    photo("settings-en");
    tap("language-ru");
    assertTrue(phone.wait(Until.hasObject(By.text("Настройки")), 4500));
    locales("es,en-GB,ru");
    tap("language-system");
    assertTrue(phone.wait(Until.hasObject(By.text("Settings")), 4500));
    assertTrue(find("language-system").isChecked());
    locales("ru-UA");
    assertTrue(phone.wait(Until.hasObject(By.text("Настройки")), 4500));
    back();
    assertEquals("Настройки", find("action-settings").getContentDescription());
    assertEquals(original, store.read());
    assertTrue(calls.isEmpty());
  }
}
