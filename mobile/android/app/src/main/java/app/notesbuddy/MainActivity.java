package app.notesbuddy;

import android.os.Bundle;
import androidx.core.view.*;
import com.facebook.react.ReactActivity;

public final class MainActivity extends ReactActivity {

  protected String getMainComponentName() {
    return "NotesBuddy";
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
