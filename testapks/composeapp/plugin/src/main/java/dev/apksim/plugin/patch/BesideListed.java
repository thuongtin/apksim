package dev.apksim.plugin.patch;

import java.util.Collection;
import java.util.Collections;

/** As {@link Beside}: found by its name alone, by one test. It names an interface no file of the app's has. */
public final class BesideListed {
  private BesideListed() {}

  public static String who() {
    Collection<String> all = Collections.singleton("plugin");
    return all.isEmpty() ? "" : all.toString();
  }
}
