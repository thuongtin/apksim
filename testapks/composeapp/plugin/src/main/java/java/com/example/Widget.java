package java.com.example;

/**
 * A class in a package under {@code java} that the platform does not have, in code loaded at run time (JavaPackageTest).
 * The test APK has one of the same name, and a loader that does not lead to it is to have this one.
 */
public class Widget extends PluginBase {
  public enum Kind { SMALL, LARGE }

  public String tell(Kind kind) {
    return "the plugin's " + kind + " " + size;
  }
}

abstract class PluginBase implements java.util.concurrent.Callable<String> {
  int size = 9;

  @Override
  public String call() {
    return ((Widget) this).tell(Widget.Kind.LARGE);
  }
}
