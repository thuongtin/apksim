package dev.apksim.plugin.patch;

import java.util.function.Supplier;

/** Package-private, and named only by {@link Beside}'s code: the JVM asks for it. */
class BesideHelper extends BesideBase {
  String join(Supplier<String> s) {
    return s.get() + tail();
  }
}
