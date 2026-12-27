package app.notesbuddy;

import android.app.Application;
import com.facebook.react.*;
import com.facebook.react.bridge.*;
import com.facebook.react.shell.MainReactPackage;
import com.facebook.react.soloader.OpenSourceMergedSoMapping;
import com.facebook.react.uimanager.ViewManager;
import com.facebook.soloader.SoLoader;
import java.io.IOException;
import java.util.*;

public final class Buddy extends Application implements ReactApplication {

  private final ReactNativeHost host = new ReactNativeHost(this) {
    public boolean getUseDeveloperSupport() {
      return false;
    }

    protected List<ReactPackage> getPackages() {
      return Arrays.asList(
        new MainReactPackage(),
        new ReactPackage() {
          public List<NativeModule> createNativeModules(ReactApplicationContext context) {
            return Arrays.asList(new ArchiveModule(context), new WifiModule(context));
          }

          public List<ViewManager> createViewManagers(ReactApplicationContext context) {
            return Arrays.asList(
              new Scanner.Manager(),
              new PairCamera.Manager(),
              new SheetSurface.Manager(),
              new Glyph.Manager()
            );
          }
        }
      );
    }
  };

  public ReactNativeHost getReactNativeHost() {
    return host;
  }

  public void onCreate() {
    super.onCreate();
    Logbook.start(this);
    RecognitionService.cleanRotations(this);
    try {
      SoLoader.init(this, OpenSourceMergedSoMapping.INSTANCE);
    } catch (IOException error) {
      throw new IllegalStateException(error);
    }
  }
}
