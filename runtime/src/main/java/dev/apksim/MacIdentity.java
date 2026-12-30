package dev.apksim;

import android.app.Application;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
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
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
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
 * -Dapksim.shell), and this class has that bundle named (the Dock shows its folder's name) and given an icon. The
 * name has to be there before the window registers the process: it is read from the APK's manifest and kept in
 * cacheRoot/identity/. The icon is drawn by the framework after the first frame, once per build of an app, and kept
 * there too.
 */
final class MacIdentity {
  /** The shell's folder, shells/N, which holds NAME.app. */
  private static final String SHELL = System.getProperty("apksim.shell");
  /** The descriptor of the namer's pipe (a cold launch). */
  private static final String NAMER = System.getProperty("apksim.namer");
  private static final int MAX_NAME = 80;  // code points
  private static final int MAX_MANIFEST = 1 << 20;
  private static final int MAX_ARSC = 256 << 20;

  private static String name;
  /** An instance's own name, after the app's; the namer cuts the app's and keeps this. */
  private static String suffix = "";
  private static boolean iconSent;
  private static String bundleId;
  private static String instance = "";
  /** This build's entry in cacheRoot/identity/: KEY.properties and KEY.icns. */
  private static Path entry;
  private static final Properties cached = new Properties();
  private static boolean url;

  private MacIdentity() {}

  /** Names this process's bundle for the launch's APK. Never fails a launch. */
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
      byte[] icns = icns();
      iconSent = icns.length > 0;
      send(name, suffix, icns, true);
    } catch (Exception e) {
      // An APK that is not there is for the launch to report.
      if (url || Files.exists(Path.of(targetArg))) System.err.println("[apksim] macOS shows this app as apksim: " + e);
      name = null;
      bundleId = "dev.apksim.app";
      // The shell's last app must not lend this process its name.
      send("apksim", "", new byte[0], true);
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

  /**
   * Has this process's shell named: by the launcher's namer or, on a warm launch, the client, both outside the sandbox
   * that keeps the shells from apps (apksim-client name_shell). Waits for it when asked: the window must not register
   * the process under the last app's name.
   */
  private static void send(String shown, String suffix, byte[] icns, boolean wait) {
    try {
      String token = ProcessHandle.current().pid() + "." + System.nanoTime();
      ByteArrayOutputStream body = new ByteArrayOutputStream();
      String number = Path.of(SHELL).getFileName().toString();
      for (String field : new String[] {number, token, shown, suffix, bundleId, instance}) {
        body.write(field.replace("\0", "").getBytes(StandardCharsets.UTF_8));
        body.write(0);
      }
      body.write(icns);
      if (!Standby.sendName(body.toByteArray())) {
        if (NAMER == null) return;  // a restart, in the shell that already has the name
        ByteArrayOutputStream message = new ByteArrayOutputStream();
        DataOutputStream head = new DataOutputStream(message);
        head.writeByte('N');
        head.writeInt(body.size());
        body.writeTo(head);
        // Append mode: nothing to truncate in a pipe.
        try (FileOutputStream pipe = new FileOutputStream("/dev/fd/" + NAMER, true)) {
          message.writeTo(pipe);
        }
      }
      Path done = Path.of(SHELL, "named");
      for (long end = System.nanoTime() + 2_000_000_000L; wait && System.nanoTime() < end; Thread.sleep(1)) {
        if (Files.exists(done) && token.equals(Files.readString(done))) return;
      }
    } catch (IOException | InterruptedException e) {
      // The process goes by the shell's last name.
    }
  }

  private static byte[] icns() throws IOException {
    return Files.exists(file(".icns")) ? Files.readAllBytes(file(".icns")) : new byte[0];
  }

  /** Tells AppKit too, in case CoreFoundation read the bundle before {@link #prepare} wrote it. */
  static void register() {
    if (name != null) SimWindow.nativeSetIdentity(name + suffix, bundleId);
  }

  /** After the app's first frame: draws the icon of a build not seen before. */
  static void firstFrame() {
    if (name == null || (iconSent && !url)) return;
    if (!url && Files.exists(file(".icns"))) {
      // Another instance of this APK drew it since this one asked for its name.
      try {
        send(name, suffix, icns(), false);
        SimWindow.nativeSetAppIcon(file(".png").toString());
      } catch (IOException e) {
        System.err.println("[apksim] the Dock icon could not be saved: " + e);
      }
      return;
    }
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
    boolean adaptive = d instanceof AdaptiveIconDrawable;
    // An older icon with a shape of its own stays as it is; a solid square gets the tile's corners.
    if (!adaptive && !solidSquare(d)) {
      d.setBounds(100, 100, 924, 924);
      d.draw(c);
      return;
    }
    c.saveLayer(0, 0, 1024, 1024, null);
    if (adaptive) {
      AdaptiveIconDrawable a = (AdaptiveIconDrawable) d;
      for (Drawable layer : new Drawable[] {a.getBackground(), a.getForeground()}) {
        if (layer == null) continue;
        layer.setBounds(-106, -106, 1130, 1130);
        layer.draw(c);
      }
    } else {
      d.setBounds(100, 100, 924, 924);
      d.draw(c);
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

  /** Whether an icon fills its square: all four corners opaque. */
  private static boolean solidSquare(Drawable d) {
    Bitmap b = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888);
    d.setBounds(0, 0, 64, 64);
    d.draw(new Canvas(b));
    boolean solid = true;
    for (int corner = 0; corner < 4; corner++) {
      solid &= Color.alpha(b.getPixel((corner & 1) * 63, (corner >> 1) * 63)) == 255;
    }
    b.recycle();
    return solid;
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
      // The .png first: an .icns that is there says both are (firstFrame).
      Path png = file(".png");
      write(png, largest);
      write(file(".icns"), icns.toByteArray());
      send(name, suffix, icns.toByteArray(), false);
      SimWindow.nativeSetAppIcon(png.toString());  // the running Dock tile: the bundle was registered without an icon
    } catch (IOException | RuntimeException e) {
      System.err.println("[apksim] the Dock icon could not be saved: " + e);
    }
  }

  private static void describe(String label, String pkg) {
    String n = clean(label);
    if (n.isEmpty()) n = pkg.isEmpty() ? "Android app" : clean(pkg);
    suffix = ownName(n);
    name = n;
    StringBuilder id = new StringBuilder("dev.apksim.app");
    for (String part : new String[] {pkg, instance}) {
      // A bundle ID is letters, digits, '-' and '.'.
      if (!part.isEmpty()) id.append('.').append(part.replaceAll("[^A-Za-z0-9.-]", "-"));
    }
    bundleId = id.toString();
  }

  /** What follows the app's name for an instance of the manager's: its own name, which the launcher passes as owner. */
  private static String ownName(String app) {
    if (System.getProperty("apksim.instanceId", "").isEmpty()) return "";
    String owner = clean(System.getProperty("apksim.owner", ""));
    return owner.isEmpty() || owner.equals(app) ? "" : " \u00b7 " + owner;
  }

  /**
   * The app's name in the window's title before the app is there: the label {@link #prepare} read from the APK or kept
   * from the last launch, else {@code file}, the APK's file name.
   */
  static String windowName(String file) {
    String label = clean(cached.getProperty("label", ""));
    return label.isEmpty() ? file + ownName(file) : label + ownName(label);
  }

  /**
   * The same once the app is there, from the framework, so in the language of its resources: the application's label,
   * else its launcher activity's, else the file's name.
   */
  static String windowName(Application app, String file) {
    String label = "";
    try {
      PackageManager pm = app.getPackageManager();
      ApplicationInfo info = app.getApplicationInfo();
      if (info.labelRes != 0 || info.nonLocalizedLabel != null) {
        label = clean(String.valueOf(info.loadLabel(pm)));
      } else {
        Intent main = pm.getLaunchIntentForPackage(app.getPackageName());
        ResolveInfo r = main == null ? null : pm.resolveActivity(main, 0);
        if (r != null && (r.activityInfo.labelRes != 0 || r.activityInfo.nonLocalizedLabel != null)) {
          label = clean(String.valueOf(r.activityInfo.loadLabel(pm)));
        }
      }
    } catch (RuntimeException e) {
      // The file's name serves.
    }
    return label.isEmpty() ? file + ownName(file) : label + ownName(label);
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
