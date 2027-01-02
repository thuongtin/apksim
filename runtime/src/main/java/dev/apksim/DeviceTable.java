package dev.apksim;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * {@code dev/apksim/devices.tsv} as it is written: who each device is and what it is made of. Both engines read it (ART's
 * build compiles this class too), so JDK types only.
 *
 * <p>A device that a launch does not name (phone, tablet, a WxH...) is apksim's own: the groups {@code +apksim-KIND}, whose
 * values are apksim's to choose, or the framework's own build. {@link #own} reads those lines alone, as every launch without a
 * named device needs them.
 */
public final class DeviceTable {
  static final String FILE = "/dev/apksim/devices.tsv";

  /** The groups of apksim's own devices, and the one they all take in. */
  private static final String OWN = "+apksim";

  private DeviceTable() {}

  /** Every device and group of the file, a group's name from "+", and by key its value, basis and source; the groups are taken in. */
  static Map<String, Map<String, String[]>> read() {
    return read("");
  }

  /** What apksim's own device of a kind (phone, foldable, tablet, desktop, tv, watch, auto, xr, glasses) says it is, by key; a phone's for any other kind. */
  public static Map<String, String> own(String kind) {
    Map<String, Map<String, String[]>> all = read(OWN);
    Map<String, String> out = new LinkedHashMap<>();
    all.getOrDefault(OWN + "-" + kind, all.getOrDefault(OWN + "-phone", Map.of())).forEach((k, v) -> out.put(k, v[0]));
    return out;
  }

  /** The lines of the devices whose names start so. */
  private static Map<String, Map<String, String[]>> read(String prefix) {
    Map<String, Map<String, String[]>> all = new LinkedHashMap<>();
    try (InputStream in = DeviceTable.class.getResourceAsStream(FILE)) {
      if (in == null) return all;
      BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
      for (String line; (line = r.readLine()) != null; ) {
        if (line.isEmpty() || line.charAt(0) == '#' || line.charAt(0) == '@' || !line.startsWith(prefix)) continue;
        String[] f = line.split("\t", -1);
        if (f.length != 5) throw new IOException("not five fields: " + line);
        Map<String, String[]> of = all.computeIfAbsent(f[0], k -> new LinkedHashMap<>());
        if (f[1].equals("include")) {
          Map<String, String[]> group = all.get(f[2]);
          if (group == null) throw new IOException("no group " + f[2] + " above " + f[0]);
          boolean inferred = f[3].equals("inferred");
          group.forEach((k, v) -> of.put(k, inferred && !v[0].isEmpty() ? new String[] {v[0], "inferred", f[4]} : v));
        } else {
          of.put(f[1], new String[] {f[2], f[3], f[4]});
        }
      }
    } catch (IOException e) {
      System.err.println("[apksim] " + FILE + ": " + e.getMessage());
    }
    return all;
  }
}
