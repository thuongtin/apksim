package dev.apksim;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The time zone module's files (/apex/com.android.tzdata on a device), which the framework reads itself for
 * android.text.format.Time and TimeUtils: tzdata, tzlookup.xml and telephonylookup.xml. The framework jar has them as
 * /usr/share/zoneinfo; its readers take paths, so a file is copied out when it is first asked for. Most apps never do.
 * It goes to the process's own scratch folder, not to java.io.tmpdir as it is then: an app may point that at a folder of
 * its own, where the files would outlive an upgrade of the framework.
 */
public final class TimeZoneData {
  private TimeZoneData() {}

  /** The host's path of a file of the module, or null when the framework jar has no such file. */
  public static synchronized String file(String name) {
    if (name.indexOf('/') >= 0) return null;
    Path dir = Storage.scratch().resolve("zoneinfo");
    Path file = dir.resolve(name);
    if (Files.exists(file)) return file.toString();
    try (InputStream in = TimeZoneData.class.getResourceAsStream("/usr/share/zoneinfo/" + name)) {
      if (in == null) return null;
      Files.createDirectories(dir);
      Path part = Files.createTempFile(dir, name, ".part");  // renamed: another process may share the folder
      Files.write(part, in.readAllBytes());
      Files.move(part, file, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
      return file.toString();
    } catch (IOException e) {
      System.err.println("[apksim] could not unpack the time zone file " + name + ": " + e);
      return null;
    }
  }
}
