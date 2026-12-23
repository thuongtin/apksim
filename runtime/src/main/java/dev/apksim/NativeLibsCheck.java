package dev.apksim;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Which entries of an APK ElfLoader puts in the app's library folder: those directly in lib/ABI/, as Android's
 * installer takes them. A name with a folder in it (../ among them) neither gets out of the folder nor keeps the other
 * libraries from it. On a plain JVM, in the folder given, by scripts/check-native-libs.sh.
 */
final class NativeLibsCheck {
  private static int failed;

  public static void main(String[] args) throws Exception {
    Path tmp = Path.of(args[0]);
    Path cache = Files.createDirectories(tmp.resolve("state/cache/app"));
    Path victim = tmp.resolve("state/cache/victim.so");
    Files.writeString(victim, "mine");
    Path apk = tmp.resolve("app.apk");
    String abi = "lib/" + HostOs.apkAbi() + "/";
    try (ZipOutputStream z = new ZipOutputStream(Files.newOutputStream(apk))) {
      for (String name : List.of("liba.so", "../../victim.so", "../../../made.so", "../libc.so",
          tmp.toAbsolutePath() + "/absolute.so", "sub/libb.so", "libz.so")) {
        z.putNextEntry(new ZipEntry(abi + name));
        z.write(name.getBytes(java.nio.charset.StandardCharsets.UTF_8));
      }
    }
    System.setProperty("apksim.apk", apk.toString());
    System.setProperty("apksim.cache", cache.toString());
    Path dir = cache.resolve("lib");
    try {
      dir = ElfLoader.libraryDir();
    } catch (IOException e) {
      check("the libraries are extracted (" + e + ")", false);
    }
    check("a file outside the folder stays as it was", Files.readString(victim).equals("mine"));
    try (Stream<Path> all = Files.walk(tmp)) {
      List<String> so = all.filter(p -> p.toString().endsWith(".so")).map(p -> tmp.relativize(p).toString()).sorted().toList();
      check("the libraries directly in " + abi + " and no others: " + so,
          so.equals(List.of("state/cache/app/lib/liba.so", "state/cache/app/lib/libz.so", "state/cache/victim.so")));
    }
    for (String lib : List.of("liba.so", "libz.so")) {
      check(lib + " has its bytes", Files.exists(dir.resolve(lib)) && Files.readString(dir.resolve(lib)).equals(lib));
    }
    System.exit(failed == 0 ? 0 : 1);
  }

  private static void check(String what, boolean ok) {
    System.out.println((ok ? "ok   " : "FAIL ") + what);
    if (!ok) failed++;
  }
}
