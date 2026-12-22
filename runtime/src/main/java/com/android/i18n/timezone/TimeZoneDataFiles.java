package com.android.i18n.timezone;

import dev.apksim.TimeZoneData;
import java.io.File;
import java.io.IOException;

/**
 * apksim's copy of the framework's TimeZoneDataFiles (ahead of it on the class path): the framework's makes its paths from
 * ANDROID_TZDATA_ROOT and ANDROID_ROOT, which a Mac's process does not have, so every file was missing. A file the
 * framework jar has is answered with its path on the host ({@link TimeZoneData}), any other with the device's.
 */
public final class TimeZoneDataFiles {
  private static final String MODULE = "/apex/com.android.tzdata";
  private static final String SYSTEM = "/system";

  private TimeZoneDataFiles() {}

  public static String[] getTimeZoneFilePaths(String fileName) {
    return new String[] {getTimeZoneModuleTzFile(fileName)};
  }

  public static String getTimeZoneModuleTzFile(String fileName) {
    String file = TimeZoneData.file(fileName);
    if (file != null) return file;
    return getTimeZoneModuleFile("tz/versioned/" + TzDataSetVersion.currentFormatMajorVersion() + "/" + fileName);
  }

  public static String getTimeZoneModuleTzVersionFile() {
    return getTimeZoneModuleTzFile(TzDataSetVersion.DEFAULT_FILE_NAME);
  }

  public static TzDataSetVersion readTimeZoneModuleVersion()
      throws IOException, TzDataSetVersion.TzDataSetException {
    return TzDataSetVersion.readFromFile(new File(getTimeZoneModuleTzVersionFile()));
  }

  public static String getTimeZoneModuleFile(String fileName) {
    return MODULE + "/etc/" + fileName;
  }

  public static String getSystemTzFile(String fileName) {
    return SYSTEM + "/usr/share/zoneinfo/" + fileName;
  }

  public static String getSystemIcuFile(String fileName) {
    return SYSTEM + "/usr/icu/" + fileName;
  }
}
