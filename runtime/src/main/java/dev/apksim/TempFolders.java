package dev.apksim;

/**
 * The name of the folders Robolectric makes under java.io.tmpdir (scripts/relocate-libs.java calls this from its
 * {@code TempDirectory}). The app's data folder is a link in one of them, so the name is on every path it reads of its
 * own files: "device-", not "robolectric-Host_run". A test run keeps the old name.
 */
public final class TempFolders {
  private TempFolders() {}

  public static String prefix(String name) {
    return TestActivities.testRun() ? "robolectric-" + name : "device-";
  }
}
