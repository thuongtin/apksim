package java.com.example;

import dev.apksim.composeapp.JavaPackageTest;
import java.util.ResourceBundle;
import java.util.function.Supplier;

/**
 * A class in a package under {@code java} that the platform does not have, as a library's gets by mistake. ART defines it
 * as any other. Its superclass is the package's alone, and that one's is the app's, in another package.
 */
public class Widget extends Base implements Comparable<Widget> {
  public enum Kind { SMALL, LARGE }

  @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
  public @interface Mark {
    Class<?> type();
    Kind kind();
  }

  public final Kind kind;

  public Widget(Kind kind) {
    this.kind = kind;
  }

  @Override
  public int compareTo(Widget other) {
    return kind.compareTo(other.kind);
  }

  /** The protected method of a superclass in another package, through the package's own. */
  @Override
  protected String told() {
    return "widget, " + super.told();
  }

  @Mark(type = Widget.class, kind = Kind.LARGE)
  public String tell() {
    return told();
  }

  public Supplier<String> later() {
    return () -> kind + " " + size;
  }

  public Kind next() {
    switch (kind) {
      case SMALL: return Kind.LARGE;
      default: return Kind.SMALL;
    }
  }

  public static Class<?> byName(String name) throws ClassNotFoundException {
    return Class.forName(name);
  }

  /** From a file of the APK, which ResourceBundle looks for with the loader of its caller's module. */
  public static String text() {
    return ResourceBundle.getBundle("java-package").getString("text");
  }

  public static void load() {
    System.loadLibrary("javapackagefixture");
  }

  /** testapks/loader-fixture/javapackagefixture.c: found by its exported name, and given by RegisterNatives. */
  public static native String exported(Widget widget);
  public native Widget registered(Widget[] widgets);
}

abstract class Base extends JavaPackageTest.Told {
  int size = 7;
}
