package dev.apksim.dex;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Predicate;
import org.objectweb.asm.Opcodes;

/**
 * Translates .dex fixtures with apksim's translator, loads each into a plain JVM and runs its
 * {@code fixture.Checks.run()} (scripts/check-translator.sh, CI). The fixtures (testapks/translator-fixture) are the
 * same Java built with R8 and with D8 in debug mode, in shapes the translator once miscompiled: they need the
 * compilers' register reuse across ints, floats and objects, which ordinary test code rarely gets. Needs no Android
 * framework: the fixture supplies its own clock.
 */
public final class TranslatorCheck {
  private TranslatorCheck() {}

  public static void main(String[] args) throws Exception {
    boolean failed = false;
    for (String path : args) {
      Path file = Path.of(path);
      // What an app may do to a final field follows its targetSdk (fixture.FinalFields): once below the change, once at it.
      for (int target : Files.isDirectory(file) ? new int[] {36} : new int[] {36, 37}) {
        dev.apksim.CompatTable.configure("fixture", target);
        System.setProperty("fixture.target", Integer.toString(target));
        failed |= !check(file);
      }
    }
    if (failed) System.exit(1);
  }

  private static boolean check(Path path) throws Exception {
    if (Files.isDirectory(path)) return checkMulti(path);
    DexFile dex = new DexFile(ByteBuffer.wrap(Files.readAllBytes(path)));
    Map<String, Integer> index = new HashMap<>();
    for (int i = 0; i < dex.classDefsSize; i++) index.put(internal(dex.className(i)), i);
    ClassLoader parent = TranslatorCheck.class.getClassLoader();
    var loader = new ClassLoader(parent) {
      @Override
      protected Class<?> findClass(String name) throws ClassNotFoundException {
        Integer at = index.get(name.replace('.', '/'));
        if (at == null) throw new ClassNotFoundException(name);
        byte[] b = new ClassTranslator(dex, at, owner -> isInterface(dex, index, parent, owner)).translate();
        return defineClass(name, b, 0, b.length);
      }
    };
    // Define the fixture clock before parent delegation can pick up the instrumented framework jar.
    if (index.containsKey("android/os/SystemClock")) loader.findClass("android.os.SystemClock");
    String failures = (String) loader.loadClass("fixture.Checks").getMethod("run").invoke(null);
    if (!failures.isEmpty()) {
      System.err.print("translator check failed: " + path.getFileName() + "\n" + failures);
      return false;
    }
    System.out.println("translator check passed: " + path.getFileName() + " (" + index.size() + " classes)");
    return true;
  }

  /**
   * A folder of classes.dex, classes2.dex...: one app over several DEX files, as R8 writes it, each class translated
   * with the whole app's hierarchy (as AppClasses does) and run() of fixture.MultiImpl or fixture.Checks the check.
   */
  private static boolean checkMulti(Path dir) throws Exception {
    java.util.List<Path> files;
    try (var st = Files.list(dir)) {
      files = st.filter(f -> f.toString().endsWith(".dex")).sorted().toList();
    }
    java.util.List<DexFile> dexes = new java.util.ArrayList<>();
    Map<String, int[]> index = new HashMap<>();
    for (Path f : files) {
      DexFile d = new DexFile(ByteBuffer.wrap(Files.readAllBytes(f)));
      for (int i = 0; i < d.classDefsSize; i++) index.putIfAbsent(internal(d.className(i)), new int[] {dexes.size(), i});
      dexes.add(d);
    }
    ClassLoader parent = TranslatorCheck.class.getClassLoader();
    // As AppClasses asks it: a class the parent has is the one loaded, whatever stub of it the app carries.
    Predicate<String> runtimes = cls -> parent.getResource(cls + ".class") != null;
    Hierarchy all = Hierarchy.of(dexes, runtimes);
    Predicate<String> interfaces = owner -> {
      int[] o = index.get(owner);
      if (o != null) return (dexes.get(o[0]).classAccess(o[1]) & Opcodes.ACC_INTERFACE) != 0;
      try {
        return Class.forName(owner.replace('/', '.'), false, parent).isInterface();
      } catch (ClassNotFoundException | LinkageError e) {
        return false;
      }
    };
    ClassLoader loader = new ClassLoader(parent) {
      @Override
      protected Class<?> findClass(String name) throws ClassNotFoundException {
        int[] at = index.get(name.replace('.', '/'));
        if (at == null) throw new ClassNotFoundException(name);
        DexFile d = dexes.get(at[0]);
        byte[] b = new ClassTranslator(d, at[1], interfaces, all).translate();
        return defineClass(name, b, 0, b.length);
      }
    };
    ArtClasses.definitions(c -> {
      int[] at = c.getClassLoader() == loader ? index.get(c.getName().replace('.', '/')) : null;
      return at == null ? null : new Hierarchy.Definition(dexes.get(at[0]), at[1]);
    });
    String checks = index.containsKey("fixture/MultiImpl") ? "fixture.MultiImpl" : "fixture.Checks";
    String failures = (String) loader.loadClass(checks).getMethod("run").invoke(null);
    if (index.containsKey(MOVED)) failures += hashesFollowConstructors(dexes, interfaces, runtimes, all);
    if (!failures.isEmpty()) {
      System.err.print("translator check failed: " + dir.getFileName() + "\n" + failures);
      return false;
    }
    System.out.println("translator check passed: " + dir.getFileName() + " (" + index.size() + " classes in " + dexes.size() + " DEX files)");
    return true;
  }

  /** The class of inherited-constructor/ that has no constructor, with its superclass in the same DEX file and its callers in another. */
  private static final String MOVED = "fixture/Far";

  /**
   * The class cache's key covers which class a constructor is found on, which other DEX files decide: were {@link #MOVED}
   * to have its own, the classes that call it would translate differently, so none of them may keep its hash.
   */
  private static String hashesFollowConstructors(
      java.util.List<DexFile> dexes, Predicate<String> interfaces, Predicate<String> runtimes, Hierarchy all) throws Exception {
    Hierarchy moved = Hierarchy.of(dexes, runtimes.or(MOVED::equals));  // the way up then stops there
    StringBuilder failures = new StringBuilder();
    int changed = 0;
    for (DexFile d : dexes) {
      for (int i = 0; i < d.classDefsSize; i++) {
        byte[] before = new ClassTranslator(d, i, interfaces, all).translate();
        if (Arrays.equals(before, new ClassTranslator(d, i, interfaces, moved).translate())) continue;
        changed++;
        byte[] hash = ClassHash.of(d, i, all);
        if (hash == null || Arrays.equals(hash, ClassHash.of(d, i, moved))) {
          failures.append(d.className(i)).append(hash == null ? ": has no hash\n" : ": its hash misses the class a constructor is on\n");
        }
      }
    }
    if (changed == 0) failures.append("no class calls a constructor of ").append(MOVED).append('\n');
    return failures.toString();
  }

  private static boolean isInterface(DexFile dex, Map<String, Integer> index, ClassLoader parent, String owner) {
    Integer at = index.get(owner);
    if (at != null) return (dex.classAccess(at) & Opcodes.ACC_INTERFACE) != 0;
    try {
      return Class.forName(owner.replace('/', '.'), false, parent).isInterface();
    } catch (ClassNotFoundException | LinkageError e) {
      return false;
    }
  }

  /** "Lfixture/Checks;" -> "fixture/Checks". */
  private static String internal(String descriptor) {
    return descriptor.substring(1, descriptor.length() - 1);
  }
}
