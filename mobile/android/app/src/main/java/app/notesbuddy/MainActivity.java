package app.notesbuddy;

import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import androidx.core.view.*;
import com.facebook.react.ReactActivity;

public final class MainActivity extends ReactActivity {

  protected String getMainComponentName() {
    return "NotesBuddy";
  }

  @Override
  public void onActivityResult(int code, int result, Intent data) {
    // The React host survives Activity recreation. A cold process has no bound source.
    if (code == ArchiveModule.SAVE_IMAGE && result == RESULT_OK) {
      var context = getReactInstanceManager().getCurrentReactContext();
      if (
        context == null ||
        !context.hasActiveReactInstance() ||
        !(context.getNativeModule("Archive") instanceof ArchiveModule module) ||
        !module.awaitingImage()
      ) {
        new AlertDialog.Builder(this)
          .setMessage(
            "ru".equals(RecognitionService.language(this))
              ? "Сохранение прервано. Открой лист и попробуй ещё раз."
              : "Save interrupted. Open the page and try again."
          )
          .setPositiveButton(android.R.string.ok, null)
          .show();
        return;
      }
    }
    super.onActivityResult(code, result, data);
  }

  protected void onCreate(Bundle state) {
    super.onCreate(null);
    WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView()).setAppearanceLightStatusBars(
      true
    );
    ViewCompat.setOnApplyWindowInsetsListener(findViewById(android.R.id.content), (v, win) -> {
      var insets = win.getInsets(
        WindowInsetsCompat.Type.systemBars() |
          WindowInsetsCompat.Type.displayCutout() |
          WindowInsetsCompat.Type.ime()
      );
      v.setPadding(insets.left, insets.top, insets.right, insets.bottom);
      return win;
    });
  }
}
