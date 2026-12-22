package fixture;

/** The outer class of the shapes Checks asks about; build.sh takes all members but Listed and Renamed off its list. */
public class Nested {
  public static class Listed {}

  /** Its class is called fixture.Elsewhere, as a minifier names one, and stays on the list. */
  public static class Renamed {}

  protected abstract static class Unlisted<T> {
    public class Deep {}
  }

  interface Shape {}

  static final Object ANONYMOUS = new Object() {};

  /** Written in an initializer: no method encloses it. */
  static final Object INITIALIZER;

  static {
    class InInitializer {}
    INITIALIZER = new InInitializer();
  }

  static Object local() {
    class Local {}
    return new Local();
  }
}
