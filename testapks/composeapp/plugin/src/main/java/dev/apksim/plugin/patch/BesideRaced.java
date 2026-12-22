package dev.apksim.plugin.patch;

/** As {@link Beside}: found by its name alone, by one test. */
public final class BesideRaced {
  private BesideRaced() {}

  public static String who() {
    return "plugin";
  }
}
