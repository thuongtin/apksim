import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * The shared library org.apache.http.legacy as the runtime gives it to an app (AppClasses, docs/internals/translator-and-caches.md
 * "Shared libraries"): Android's own build of it, which runs on ART's core library, made to run on the JDK's.
 *
 * <pre>
 * java -cp "$(ls work/lib/asm*.jar | tr '\n' :)" scripts/legacy-http.java make IN.jar OUT.jar        (build.sh)
 * java -cp "$(ls work/lib/asm*.jar | tr '\n' :)" scripts/legacy-http.java check JAR PLATFORM.jar...  (legacy-http-check.sh)
 * java -cp "$(ls work/lib/asm*.jar | tr '\n' :)" scripts/legacy-http.java verify JAR CLASSPATH          (legacy-http-check.sh)
 * </pre>
 *
 * {@code make} writes OUT with the calls to System.arraycopy's overloads for one primitive type, which only ART has, as
 * calls to the one for Object. {@code check} resolves every method and field JAR's code names against JAR, the
 * PLATFORM jars and the JDK, and lists those found nowhere, each a NoSuchMethodError or NoClassDefFoundError on the
 * day an app gets there. {@code verify} has the JVM's verifier look at each class of JAR, a per-APK AOT cache's, behind
 * CLASSPATH: a launch does not verify, but the cache leaves out a class that fails.
 */
public class LegacyHttp {
  static final String ARRAYCOPY = "(Ljava/lang/Object;ILjava/lang/Object;II)V";

  public static void main(String[] a) throws IOException {
    if (a.length == 3 && a[0].equals("make")) {
      make(Path.of(a[1]), Path.of(a[2]));
    } else if (a.length >= 3 && a[0].equals("check")) {
      System.exit(check(a[1], Arrays.asList(a).subList(1, a.length)) ? 0 : 1);
    } else if (a.length == 3 && a[0].equals("verify")) {
      System.exit(verify(a[1], a[2]) ? 0 : 1);
    } else {
      System.err.println("usage: legacy-http.java make IN OUT | check JAR PLATFORM... | verify JAR CLASSPATH");
      System.exit(2);
    }
  }

  static void make(Path in, Path out) throws IOException {
    Files.createDirectories(out.toAbsolutePath().getParent());
    Path tmp = out.resolveSibling(out.getFileName() + ".new");
    int[] rewritten = {0};
    try (ZipFile z = new ZipFile(in.toFile()); ZipOutputStream o = new ZipOutputStream(Files.newOutputStream(tmp))) {
      for (ZipEntry e : z.stream().toList()) {
        if (!e.getName().endsWith(".class")) continue;
        ZipEntry copy = new ZipEntry(e.getName());
        copy.setTime(e.getTime());
        o.putNextEntry(copy);
        o.write(forTheJdk(z.getInputStream(e).readAllBytes(), rewritten));
      }
    }
    Files.move(tmp, out, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    System.out.println("legacy-http: " + out.getFileName() + ", " + rewritten[0] + " calls to ART's System.arraycopy overloads rewritten");
  }

  static byte[] forTheJdk(byte[] b, int[] rewritten) {
    ClassReader r = new ClassReader(b);
    ClassWriter w = new ClassWriter(r, 0);
    r.accept(new ClassVisitor(Opcodes.ASM9, w) {
      @Override public MethodVisitor visitMethod(int acc, String n, String d, String s, String[] ex) {
        return new MethodVisitor(Opcodes.ASM9, super.visitMethod(acc, n, d, s, ex)) {
          @Override public void visitMethodInsn(int op, String owner, String name, String desc, boolean itf) {
            if (owner.equals("java/lang/System") && name.equals("arraycopy") && !desc.equals(ARRAYCOPY)) {
              desc = ARRAYCOPY;
              rewritten[0]++;
            }
            super.visitMethodInsn(op, owner, name, desc, itf);
          }
        };
      }
    }, 0);
    return w.toByteArray();
  }

  // ------------------------------------------------------------------------------------------------- check

  /**
   * Known to be missing. HttpsConnection, of the request queue the old WebView had (no part of the SDK's library),
   * sets up its TLS sessions through a Conscrypt that has since changed.
   */
  static final Set<String> KNOWN = Set.of(
      "com/android/org/conscrypt/OpenSSLContextImpl engineGetClientSessionContext()Lcom/android/org/conscrypt/ClientSessionContext;");

  record Info(String superName, String[] interfaces, Set<String> members) {}

  static final java.util.Map<String, Info> INFOS = new java.util.HashMap<>();
  static final List<ZipFile> JARS = new ArrayList<>();

  static Info info(String name) throws IOException {
    if (INFOS.containsKey(name)) return INFOS.get(name);
    byte[] b = null;
    for (ZipFile z : JARS) {
      ZipEntry e = z.getEntry(name + ".class");
      if (e != null) {
        b = z.getInputStream(e).readAllBytes();
        break;
      }
    }
    if (b == null) {
      try (InputStream s = ClassLoader.getPlatformClassLoader().getResourceAsStream(name + ".class")) {
        if (s != null) b = s.readAllBytes();
      }
    }
    Info i = null;
    if (b != null) {
      ClassReader r = new ClassReader(b);
      Set<String> members = new HashSet<>();
      r.accept(new ClassVisitor(Opcodes.ASM9) {
        @Override public MethodVisitor visitMethod(int acc, String n, String d, String s, String[] e) {
          members.add(n + d);
          return null;
        }
        @Override public FieldVisitor visitField(int acc, String n, String d, String s, Object v) {
          members.add(n + ":" + d);
          return null;
        }
      }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
      i = new Info(r.getSuperName(), r.getInterfaces(), members);
    }
    INFOS.put(name, i);
    return i;
  }

  static boolean has(String owner, String member) throws IOException {
    if (owner.startsWith("[")) return true;  // an array's clone and length
    Info i = info(owner);
    if (i == null) return false;
    if (i.members.contains(member)) return true;
    if (i.superName != null && has(i.superName, member)) return true;
    for (String f : i.interfaces) if (has(f, member)) return true;
    return false;
  }

  static boolean check(String jar, List<String> jars) throws IOException {
    for (String j : jars) JARS.add(new ZipFile(j));
    Set<String> named = new TreeSet<>();
    int classes = 0;
    for (ZipEntry e : JARS.get(0).stream().toList()) {
      if (!e.getName().endsWith(".class")) continue;
      classes++;
      new ClassReader(JARS.get(0).getInputStream(e).readAllBytes()).accept(new ClassVisitor(Opcodes.ASM9) {
        @Override public MethodVisitor visitMethod(int acc, String n, String d, String s, String[] ex) {
          return new MethodVisitor(Opcodes.ASM9) {
            @Override public void visitMethodInsn(int op, String owner, String name, String desc, boolean itf) {
              named.add(owner + " " + name + desc);
            }
            @Override public void visitFieldInsn(int op, String owner, String name, String desc) {
              named.add(owner + " " + name + ":" + desc);
            }
          };
        }
      }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
    }
    int missing = 0;
    for (String n : named) {
      int at = n.indexOf(' ');
      if (KNOWN.contains(n) || has(n.substring(0, at), n.substring(at + 1))) continue;
      System.out.println("FAIL the library's code names " + n + ", which neither the framework nor the JDK has");
      missing++;
    }
    if (missing == 0) System.out.println("ok   the library's " + classes + " classes link (" + named.size() + " methods and fields)");
    return missing == 0;
  }

  // ------------------------------------------------------------------------------------------------ verify

  static boolean verify(String jar, String classPath) throws IOException {
    List<URL> path = new ArrayList<>();
    for (String p : (classPath + ":" + jar).split(":")) if (!p.isEmpty()) path.add(Path.of(p).toUri().toURL());
    int classes = 0, failed = 0;
    try (ZipFile z = new ZipFile(jar); URLClassLoader loader = new URLClassLoader(path.toArray(new URL[0]), ClassLoader.getPlatformClassLoader())) {
      for (ZipEntry e : z.stream().toList()) {
        String name = e.getName().replace(".class", "").replace('/', '.');
        classes++;
        try {
          Class.forName(name, false, loader).getDeclaredMethods();  // links the class, which verifies it, and runs none of its code
        } catch (ClassNotFoundException | LinkageError x) {
          System.out.println("FAIL " + name + ": " + x.toString().split("  Current Frame")[0].strip());
          failed++;
        }
      }
    }
    if (failed == 0) System.out.println("ok   the " + classes + " classes in the cache's jar verify");
    return failed == 0;
  }
}
