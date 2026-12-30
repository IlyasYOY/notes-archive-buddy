package app.notesbuddy;

import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.view.View;
import androidx.lifecycle.ViewTreeLifecycleOwner;
import com.facebook.react.uimanager.SimpleViewManager;
import com.facebook.react.uimanager.ThemedReactContext;

/** Shade the entire dropdown window while keeping its menu and touch targets inside the insets. */
final class MenuScrim extends SimpleViewManager<View> {

  @Override
  public String getName() {
    return "BuddyMenuScrim";
  }

  @Override
  protected View createViewInstance(ThemedReactContext context) {
    return new View(context) {
      @Override
      protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        int shade = context.getColor(R.color.menu_scrim);
        if (ViewTreeLifecycleOwner.get(this) instanceof Dialog dialog) {
          // The dialog owns the shade and its fade. Nothing on the activity needs restoring.
          var window = dialog.getWindow();
          window.setBackgroundDrawable(new ColorDrawable(shade));
          if (Build.VERSION.SDK_INT < 35) window.setNavigationBarColor(Color.TRANSPARENT);
        } else {
          setBackgroundColor(shade);
        }
      }
    };
  }
}
