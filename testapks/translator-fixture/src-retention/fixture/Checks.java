package fixture;

import java.lang.annotation.Annotation;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/**
 * Reads annotations whose types carry no @Retention (build.sh takes it from Storage). ART shows them, because the DEX file marks each use as
 * visible at run time; the JVM asks the annotation's type.
 */
public final class Checks {
  private Checks() {}

  /** No @Retention: CLASS in Java, so the DEX file marks its use for the build only. */
  @interface BuildOnly {}

  /** Its own @Retention is kept. */
  @Retention(RetentionPolicy.CLASS)
  @interface Explicit {}

  @Storage(key = "class", shared = true)
  @BuildOnly
  static class Marked {
    @Storage(key = "field")
    public String field;

    @Storage(key = "method")
    public void method(@Storage(key = "parameter") String p) {}
  }

  private static String check(String what, Object got, Object want) {
    return want.equals(got) ? "" : what + ": expected " + want + ", got " + got + "\n";
  }

  private static String key(Storage s) {
    return s == null ? "no annotation" : s.key() + " " + s.shared();
  }

  public static String run() {
    try {
      java.lang.reflect.Method method = null;
      for (java.lang.reflect.Method m : Marked.class.getDeclaredMethods()) if (m.getParameterCount() == 1) method = m;
      Annotation[] parameter = method.getParameterAnnotations()[0];
      return check("a class's", key(Marked.class.getAnnotation(Storage.class)), "class true")
          + check("a field's", key(Marked.class.getDeclaredFields()[0].getAnnotation(Storage.class)), "field false")
          + check("a method's", key(method.getAnnotation(Storage.class)), "method false")
          + check("a parameter's", parameter.length == 0 ? "no annotation" : key((Storage) parameter[0]), "parameter false")
          + check("one for the build only", Marked.class.getAnnotations().length, 1)
          + check("a type's own retention", Explicit.class.getAnnotation(Retention.class).value(), RetentionPolicy.CLASS);
    } catch (RuntimeException | Error e) {
      return e + "\n";
    }
  }
}
