package dev.apksim.plugin.patch;

/** Asked for while {@link BesideHelper} is being defined. */
abstract class BesideBase {
  String tail() {
    return "+helper";
  }
}
