package dev.apksim;

import android.app.Application;
import android.content.pm.ApplicationInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path.Direction;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import org.robolectric.RuntimeEnvironment;

/**
 * The name and icon macOS shows for an instance (Dock, menu bar, Cmd+Tab). macOS takes them from the bundle a process
 * runs from, so the launcher starts the JVM from a small .app of this process's own (apksim-client shell:
 * -Dapksim.shell), and this class writes that bundle's Info.plist and icon. The name has to be there before the window
 * registers the process: it is read from the APK's manifest and kept in cacheRoot/identity/. The icon is drawn by the
 * framework after the first frame, once per build of an app, and kept there too.
 */
final class MacIdentity {
  private static final String SHELL = System.getProperty("apksim.shell");
  private static final int MAX_NAME = 80;  // code points
  private static final int MAX_MANIFEST = 1 << 20;
  private static final int MAX_ARSC = 256 << 20;

  private static String name;
  private static String bundleId;
  private static String instance = "";
  /** This build's entry in cacheRoot/identity/: KEY.properties and KEY.icns. */
  private static Path entry;
  private static final Properties cached = new Properties();
  private static boolean url;

  private MacIdentity() {}

  /** Writes this process's bundle for the launch's APK. Never fails a launch. */
  static void prepare(String targetArg, Path update, String displayName) {
    if (SHELL == null) return;
    try {
      url = update == null && ApkDownloader.isUrl(targetArg);
      instance = System.getProperty("apksim.instanceId", "");
      Path target = url ? null : update != null ? update : Path.of(targetArg).toAbsolutePath();
      String key = url ? targetArg : target.toString();
      entry = Path.of(System.getProperty("apksim.cacheRoot"), "identity", sha(key));
      String stamp = url ? "url" : stamp(target);
      Properties p = new Properties();
      try (Reader in = Files.newBufferedReader(file(".properties"))) {
        p.load(in);
      } catch (IOException e) {
        // not seen before
      }
      // A label and icon are those of one language: --locale's, or the app's own (localeChanged).
      String locale = System.getProperty("apksim.locale", "");
      if (!locale.isEmpty()) stamp += " " + locale;
      if (stamp.equals(p.getProperty("stamp"))) {
        cached.putAll(p);
      } else {
        Files.deleteIfExists(file(".icns"));
        cached.setProperty("stamp", stamp);
        if (target != null) read(target, cached);
        store();
      }
      describe(cached.getProperty("label", displayName.replaceFirst("(?i)\\.(apk|apks|xapk|apkm)$", "")),
          cached.getProperty("package", ""));
      writeBundle();
    } catch (Exception e) {
      System.err.println("[apksim] macOS shows this app as apksim: " + e);
      forget();
    }
  }

  /** The app chose another language (LocaleManager): the next launch reads its label and icon again. */
  static void localeChanged() {
    if (entry == null) return;
    try {
      // Here, not looked up as a launch starts: reading the slot's locales there cost 4-24 ms on a busy Mac.
      Files.deleteIfExists(file(".properties"));
    } catch (IOException e) {
      // the old label stays until the APK changes
    }
  }

  /** The shell's last app must not lend this process its name. */
  private static void forget() {
    name = null;
    try {
      Files.deleteIfExists(Path.of(SHELL, "Contents", "Info.plist"));
    } catch (IOException e) {
      // it keeps that name
    }
  }

  /** Tells AppKit too, in case CoreFoundation read the bundle before {@link #prepare} wrote it. */
  static void register() {
    if (name != null) SimWindow.nativeSetIdentity(name, bundleId);
  }

  /** After the app's first frame: draws the icon of a build not seen before. */
  static void firstFrame() {
    if (name == null || (!url && Files.exists(file(".icns")))) return;
    new Handler(Looper.getMainLooper()).post(MacIdentity::drawIcon);
  }

  private static void drawIcon() {
    try {
      Application app = RuntimeEnvironment.getApplication();
      ApplicationInfo info = app.getApplicationInfo();
      // The framework's answer (a localized or indirect label) is the one the next launch shows.
      String label = String.valueOf(info.loadLabel(app.getPackageManager()));
      if (!label.equals(cached.getProperty("label")) || !info.packageName.equals(cached.getProperty("package"))) {
        cached.setProperty("label", label);
        cached.setProperty("package", info.packageName);
        store();
      }
      Bitmap icon = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888);
      Canvas c = new Canvas(icon);
      c.scale(0.5f, 0.5f);  // drawn on Apple's 1024 grid
      int saved = c.getSaveCount();
      try {
        paint(c, DeviceControls.launcherIcon(app));
      } catch (RuntimeException e) {
        c.restoreToCount(saved);  // a layer paint left open would keep the letter
        letter(c, label);
      }
      // Scaling and PNG compression stay off the app's main thread.
      Thread t = new Thread(() -> save(icon), "apksim-mac-icon");
      t.setDaemon(true);
      t.start();
    } catch (Exception e) {
      System.err.println("[apksim] the Dock icon could not be drawn: " + e);
    }
  }

  /** An 824 tile with rounded corners at 100, as macOS app icons are. An adaptive icon's layers are 1.5 times it. */
  private static void paint(Canvas c, Drawable d) {
    if (!(d instanceof AdaptiveIconDrawable)) {
      d.setBounds(100, 100, 924, 924);
      d.draw(c);
      return;
    }
    AdaptiveIconDrawable a = (AdaptiveIconDrawable) d;
    c.saveLayer(0, 0, 1024, 1024, null);
    for (Drawable layer : new Drawable[] {a.getBackground(), a.getForeground()}) {
      if (layer == null) continue;
      layer.setBounds(-106, -106, 1130, 1130);
      layer.draw(c);
    }
    // Outside the tile goes: DST_IN with everything but the rounded rectangle transparent.
    android.graphics.Path tile = new android.graphics.Path();
    tile.addRoundRect(new RectF(100, 100, 924, 924), 185, 185, Direction.CW);
    Paint mask = new Paint(Paint.ANTI_ALIAS_FLAG);
    mask.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
    Bitmap shape = Bitmap.createBitmap(1024, 1024, Bitmap.Config.ARGB_8888);
    Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    fill.setColor(Color.BLACK);
    new Canvas(shape).drawPath(tile, fill);
    c.drawBitmap(shape, 0, 0, mask);
    c.restore();
    shape.recycle();
  }

  /** For an icon that will not load: the label's first character on a grey tile. */
  private static void letter(Canvas c, String label) {
    Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    p.setColor(0xff5f6368);
    c.drawRoundRect(new RectF(100, 100, 924, 924), 185, 185, p);
    p.setColor(Color.WHITE);
    p.setTextSize(480);
    p.setTextAlign(Paint.Align.CENTER);
    String s = clean(label);
    if (!s.isEmpty()) c.drawText(s.substring(0, s.offsetByCodePoints(0, 1)), 512, 680, p);
  }

  private static synchronized void save(Bitmap big) {
    try {
      // icns: a type and length, then PNG entries by size (ic09 512, ic08 256, ic07 128).
      ByteArrayOutputStream body = new ByteArrayOutputStream();
      DataOutputStream out = new DataOutputStream(body);
      byte[] largest = null;
      String[] types = {"ic09", "ic08", "ic07"};
      for (int i = 0; i < types.length; i++) {
        Bitmap b = i == 0 ? big : Bitmap.createScaledBitmap(big, 512 >> i, 512 >> i, true);
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.PNG, 100, png);
        if (i == 0) largest = png.toByteArray();
        out.writeBytes(types[i]);
        out.writeInt(png.size() + 8);
        png.writeTo(out);
      }
      ByteArrayOutputStream icns = new ByteArrayOutputStream();
      DataOutputStream head = new DataOutputStream(icns);
      head.writeBytes("icns");
      head.writeInt(body.size() + 8);
      body.writeTo(head);
      write(file(".icns"), icns.toByteArray());
      writeBundle();
      Path png = Path.of(SHELL, "Contents", "Resources", "icon.png");
      write(png, largest);
      SimWindow.nativeSetAppIcon(png.toString());  // the running Dock tile: the bundle was registered without an icon
    } catch (IOException | RuntimeException e) {
      System.err.println("[apksim] the Dock icon could not be saved: " + e);
    }
  }

  private static synchronized void writeBundle() throws IOException {
    Path contents = Path.of(SHELL, "Contents");
    Path icns = contents.resolve("Resources").resolve("app.icns");
    boolean icon = Files.exists(file(".icns"));
    boolean changed = false;
    if (icon) changed = update(icns, Files.readAllBytes(file(".icns")));
    else changed = Files.deleteIfExists(icns);  // the last app's in this shell
    String why = " is used by the Android app running in apksim.";
    StringBuilder s = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<plist version=\"1.0\"><dict>\n");
    string(s, "CFBundleExecutable", "java");
    string(s, "CFBundleIdentifier", bundleId);
    // `instance delete` removes the shells that carry its id (scripts/instance.py).
    if (!instance.isEmpty()) string(s, "ApksimInstance", instance);
    string(s, "CFBundleName", name);
    string(s, "CFBundleDisplayName", name);
    string(s, "CFBundlePackageType", "APPL");
    if (icon) string(s, "CFBundleIconFile", "app.icns");
    string(s, "NSMicrophoneUsageDescription", "The microphone" + why);
    string(s, "NSCameraUsageDescription", "The camera" + why);
    s.append("<key>NSHighResolutionCapable</key><true/>\n</dict></plist>\n");
    changed |= update(contents.resolve("Info.plist"), s.toString().getBytes(StandardCharsets.UTF_8));
    // LaunchServices keeps what it read of a bundle until the bundle's date changes, and reading it anew delays the
    // window: the date changes only with the content.
    if (changed) Files.setLastModifiedTime(Path.of(SHELL), FileTime.fromMillis(System.currentTimeMillis()));
  }

  /** Writes a file that does not already hold this, and says whether it did. */
  private static boolean update(Path file, byte[] data) throws IOException {
    if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && Arrays.equals(Files.readAllBytes(file), data)) return false;
    write(file, data);
    return true;
  }

  private static void string(StringBuilder s, String key, String value) {
    s.append("<key>").append(key).append("</key><string>")
        .append(value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")).append("</string>\n");
  }

  private static void describe(String label, String pkg) {
    String n = clean(label);
    if (n.isEmpty()) n = pkg.isEmpty() ? "Android app" : clean(pkg);
    if (!instance.isEmpty()) {
      String owner = clean(System.getProperty("apksim.owner", ""));
      if (!owner.isEmpty() && !owner.equals(n)) n = n + " \u00b7 " + owner;
    }
    name = n;
    StringBuilder id = new StringBuilder("dev.apksim.app");
    for (String part : new String[] {pkg, instance}) {
      // A bundle ID is letters, digits, '-' and '.'.
      if (!part.isEmpty()) id.append('.').append(part.replaceAll("[^A-Za-z0-9.-]", "-"));
    }
    bundleId = id.toString();
  }

  /** One line of text that XML takes: no control, format (bidi overrides) or unpaired characters, and not endless. */
  static String clean(String s) {
    StringBuilder b = new StringBuilder();
    int n = 0;
    boolean space = false;
    for (int i = 0; i < s.length() && n < MAX_NAME; ) {
      int c = s.codePointAt(i);
      i += Character.charCount(c);
      if (Character.isWhitespace(c) || Character.isSpaceChar(c)) {
        space = b.length() > 0;
        continue;
      }
      int type = Character.getType(c);
      // The zero-width joiner stays: emoji and several scripts are written with it.
      if (type == Character.CONTROL || type == Character.SURROGATE || type == Character.UNASSIGNED
          || (type == Character.FORMAT && c != 0x200d) || c == 0xfffe || c == 0xffff) continue;
      if (space) {
        b.append(' ');
        n++;
        space = false;
      }
      b.appendCodePoint(c);
      n++;
    }
    return b.toString();
  }

  /** The package and label of an APK, a folder of splits or an archive of them, into `out`. What fails is left out. */
  private static void read(Path target, Properties out) {
    try {
      if (Files.isDirectory(target)) {
        try (DirectoryStream<Path> dir = Files.newDirectoryStream(target, "*.apk")) {
          for (Path apk : dir) {
            if (Splits.packageAndSplit(apk)[1].isEmpty()) {
              readApk(apk, out);
              return;
            }
          }
        }
        return;
      }
      try (ZipFile zip = new ZipFile(target.toFile())) {
        if (zip.getEntry("AndroidManifest.xml") != null) {
          readApk(target, out);
          return;
        }
        for (Enumeration<? extends ZipEntry> all = zip.entries(); all.hasMoreElements(); ) {
          ZipEntry e = all.nextElement();
          if (!e.getName().endsWith(".apk") || !isBase(zip, e)) continue;
          Path base = Files.createTempFile("apksim-identity", ".apk");
          try (InputStream in = zip.getInputStream(e)) {
            Files.copy(in, base, StandardCopyOption.REPLACE_EXISTING);
            readApk(base, out);
          } finally {
            Files.deleteIfExists(base);
          }
          return;
        }
      }
    } catch (IOException | RuntimeException e) {
      // The file's name serves until the first frame.
    }
  }

  private static boolean isBase(ZipFile zip, ZipEntry apk) throws IOException {
    try (ZipInputStream in = new ZipInputStream(zip.getInputStream(apk))) {
      for (ZipEntry e; (e = in.getNextEntry()) != null; ) {
        if (e.getName().equals("AndroidManifest.xml")) {
          return !manifest(in.readNBytes(MAX_MANIFEST)).containsKey("split");
        }
      }
    }
    return false;
  }

  /** The attributes of `manifest`, and the label of `application` under "label". */
  private static Map<String, String> manifest(byte[] axml) {
    Map<String, String> found = new HashMap<>();
    List<String> open = new ArrayList<>();
    Axml.parse(axml, 4096, false, (tag, attrs) -> {
      if (tag.equals("manifest")) found.putAll(attrs);
      else if (tag.equals("application") && attrs.get("android:label") != null) {
        found.put("label", attrs.get("android:label"));
      }
    });
    return found;
  }

  private static void readApk(Path apk, Properties out) throws IOException {
    try (ZipFile zip = new ZipFile(apk.toFile())) {
      Map<String, String> m = manifest(bytes(zip, "AndroidManifest.xml", MAX_MANIFEST));
      if (m.get("package") != null) out.setProperty("package", m.get("package"));
      String label = m.get("label");
      if (label != null && label.startsWith("@0x")) {
        label = Arsc.stringValue(bytes(zip, "resources.arsc", MAX_ARSC),
            Integer.parseUnsignedInt(label.substring(3), 16));
      }
      if (label != null) out.setProperty("label", label);
    }
  }

  private static byte[] bytes(ZipFile zip, String entry, int max) throws IOException {
    ZipEntry e = zip.getEntry(entry);
    if (e == null || e.getSize() > max) throw new IOException("no usable " + entry);
    try (InputStream in = zip.getInputStream(e)) {
      return in.readNBytes(max);
    }
  }

  /** Changes when the file, or a folder's APKs, do. */
  private static String stamp(Path target) throws IOException {
    long size = 0, time = 0;
    if (Files.isDirectory(target)) {
      try (DirectoryStream<Path> dir = Files.newDirectoryStream(target, "*.apk")) {
        for (Path p : dir) {
          size += Files.size(p);
          time = Math.max(time, Files.getLastModifiedTime(p).toMillis());
        }
      }
    } else {
      size = Files.size(target);
      time = Files.getLastModifiedTime(target).toMillis();
    }
    return size + ":" + time;
  }

  private static String sha(String s) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)), 0, 12);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static Path file(String suffix) {
    return entry.resolveSibling(entry.getFileName() + suffix);
  }

  private static void store() throws IOException {
    ByteArrayOutputStream b = new ByteArrayOutputStream();
    try (Writer w = new java.io.OutputStreamWriter(b, StandardCharsets.UTF_8)) {
      cached.store(w, null);
    }
    write(file(".properties"), b.toByteArray());
  }

  /** Whole or not at all: two launches of one app write the same cache entry. */
  private static void write(Path file, byte[] data) throws IOException {
    // Not when it is there: the sandbox answers mkdir of a shell's folder with "not permitted", not "exists".
    if (!Files.isDirectory(file.getParent())) Files.createDirectories(file.getParent());
    Path tmp = Files.createTempFile(file.getParent(), ".new", null);
    try {
      Files.write(tmp, data);
      Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE);
    } finally {
      Files.deleteIfExists(tmp);
    }
  }
}
