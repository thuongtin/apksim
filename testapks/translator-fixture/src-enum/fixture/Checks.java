package fixture;

import java.lang.annotation.RetentionPolicy;
import java.util.Arrays;

/**
 * Reads enum constants from annotations as a minified app has them: DEX names each by its field, which R8 renamed. The
 * enums are in another DEX file than this class (build.sh makes it a feature of the app that holds them).
 */
public final class Checks {
  private Checks() {}

  @EnumMarks.Mark(one = EnumMarks.Plain.SECOND, swapped = {EnumMarks.Swapped.a, EnumMarks.Swapped.b},
      rich = {EnumMarks.Rich.NULL_ARGUMENT, EnumMarks.Rich.LONG_ARGUMENT}, nested = @EnumMarks.Inner(EnumMarks.Plain.FIRST),
      platform = RetentionPolicy.CLASS)
  static final class Marked {}

  private static String expect(String what, Object got, Object want) {
    return want.equals(got) ? "" : what + ": expected " + want + ", got " + got + "\n";
  }

  private static String read(String what, java.util.function.Supplier<Object> value, Object want) {
    try {
      return expect(what, value.get(), want);
    } catch (RuntimeException | Error e) {
      return what + ": " + e + "\n";
    }
  }

  public static String run() {
    EnumMarks.Mark m = Marked.class.getAnnotation(EnumMarks.Mark.class);
    return read("one", m::one, EnumMarks.Plain.SECOND)
        + read("an array of swapped names", () -> Arrays.asList(m.swapped()), Arrays.asList(EnumMarks.Swapped.a, EnumMarks.Swapped.b))
        + read("constants with a class of their own", () -> Arrays.asList(m.rich()),
            Arrays.asList(EnumMarks.Rich.NULL_ARGUMENT, EnumMarks.Rich.LONG_ARGUMENT))
        + read("a nested annotation", () -> m.nested().value(), EnumMarks.Plain.FIRST)
        + read("a default value", m::unset, EnumMarks.Plain.THIRD)
        + read("the platform's enum", m::platform, RetentionPolicy.CLASS)
        + read("a name", () -> m.one().name(), "SECOND")
        + read("another class's call", () -> m.rich()[0].show() + m.rich()[1].show(), "twoone");
  }
}
