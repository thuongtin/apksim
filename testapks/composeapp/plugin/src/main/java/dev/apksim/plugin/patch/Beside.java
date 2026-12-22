package dev.apksim.plugin.patch;

import java.util.concurrent.Callable;

/**
 * A class DexLoadingTest reaches through a loader it has put above the app's own, which takes it from the plugin's file
 * with DexFile.loadClass. As for {@link Added}, no other test loads it, and it names nothing outside this package.
 */
public final class Beside implements Callable<String> {
  @Override
  public String call() {
    return new BesideHelper().join(() -> "beside");
  }
}
