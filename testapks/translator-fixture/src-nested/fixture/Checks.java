package fixture;

import java.lang.reflect.Modifier;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;

/**
 * Asks how classes are nested when the outer class does not list them, as minifiers leave it. ART answers from the class
 * itself; the JVM asks the outer one too and threw IncompatibleClassChangeError.
 */
public final class Checks {
  private Checks() {}

  /** Its type's owner is asked for by the JDK, not by app code. */
  static Nested.Unlisted<String> generic;

  private static final StringBuilder failures = new StringBuilder();

  public static String run() {
    kind(Nested.Listed.class, "Listed", "fixture.Nested.Listed", Nested.class, "member");
    kind(Nested.Renamed.class, "Renamed", "fixture.Nested.Renamed", Nested.class, "member");
    kind(Nested.Unlisted.class, "Unlisted", "fixture.Nested.Unlisted", Nested.class, "member");
    kind(Nested.Unlisted.Deep.class, "Deep", "fixture.Nested.Unlisted.Deep", Nested.Unlisted.class, "member");
    kind(Nested.Shape.class, "Shape", "fixture.Nested.Shape", Nested.class, "member");
    kind(Nested.INITIALIZER.getClass(), "InInitializer", "fixture.Nested.InInitializer", Nested.class, "member");
    kind(Nested.local().getClass(), "Local", null, null, "local");
    kind(Nested.ANONYMOUS.getClass(), "", null, null, "anonymous");
    kind(Nested.class, "Nested", "fixture.Nested", null, "top");
    kind(Nested.Unlisted[][].class, "Unlisted[][]", "fixture.Nested.Unlisted[][]", null, "top");
    kind(int[].class, "int[]", "int[]", null, "top");
    Function<Class<?>, Object> simple = Class::getSimpleName, declaring = Class::getDeclaringClass;
    check("Unlisted's simple name by a method reference", simple.apply(Nested.Unlisted.class), "Unlisted");
    check("Unlisted's declaring class by a method reference", declaring.apply(Nested.Unlisted.class), Nested.class);
    check("a local class's encloser", Nested.local().getClass().getEnclosingMethod().getName(), "local");
    check("Unlisted's modifiers", Modifier.toString(Nested.Unlisted.class.getModifiers()), "protected abstract static");
    try {
      check("a field's generic type", Checks.class.getDeclaredField("generic").getGenericType().toString().contains("Unlisted"), true);
    } catch (ReflectiveOperationException | LinkageError e) {
      failures.append("  a field of a nested generic type: ").append(e).append('\n');
    }
    Set<String> members = new TreeSet<>();
    for (Class<?> c : Nested.class.getDeclaredClasses()) members.add(c.getName());
    check("the outer class's members", members.toString(), "[fixture.Elsewhere, fixture.Nested$Listed]");
    try {
      check("a member of a class that is not there", Gone.Orphan.class.getDeclaringClass(), "NoClassDefFoundError");
    } catch (NoClassDefFoundError expected) {
      // As on ART, which cannot find the class the annotation names.
    }
    return failures.toString();
  }

  private static void kind(Class<?> c, String simple, String canonical, Class<?> declaring, String kind) {
    try {
      check(c + " getSimpleName", c.getSimpleName(), simple);
      check(c + " getCanonicalName", c.getCanonicalName(), canonical);
      check(c + " getDeclaringClass", c.getDeclaringClass(), declaring);
      check(c + " getEnclosingClass", c.getEnclosingClass(), kind.equals("top") ? null : declaring != null ? declaring : Nested.class);
      check(c + " is", (c.isMemberClass() ? "member" : "") + (c.isLocalClass() ? "local" : "")
          + (c.isAnonymousClass() ? "anonymous" : ""), kind.equals("top") ? "" : kind);
    } catch (LinkageError e) {
      failures.append("  ").append(c.getName()).append(": ").append(e).append('\n');
    }
  }

  private static void check(String what, Object got, Object want) {
    if (want == null ? got != null : !want.equals(got)) {
      failures.append("  ").append(what).append(": expected ").append(want).append(", got ").append(got).append('\n');
    }
  }
}
