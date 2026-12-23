package dev.apksim;

import static org.objectweb.asm.Opcodes.*;

import java.lang.invoke.MethodHandles;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.security.cert.Certificate;
import java.util.Collection;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;

/**
 * Classes of the app's in a package under {@code java} that the JDK does not have ({@code java.com.example}, which a
 * library's sources get by mistake). ART defines them like any other. The JVM lets only its boot and platform loaders
 * define a class whose name starts with {@code java.}, and has no switch for it, but it tells the platform loader by its
 * class ({@code SystemDictionary::is_platform_class_loader}): another object of that class may define them too.
 *
 * <p>So each loader that has such classes gets a platform loader of its own, whose parent it is: their names stay what
 * the app's code, its JNI calls and its manifest have, and what they name is found where the app's other classes find
 * it. {@code Class.getClassLoader()} answers the app's loader, as for those. The JVM's application loader, which has the
 * APKs' classes, does not ask us for one by itself: {@link #claim} gives it a parent that does.
 */
final class JavaPackages {
  private JavaPackages() {}

  private static final ClassLoader SYSTEM = ClassLoader.getSystemClassLoader();

  /** Whether an ordinary loader may not define the class ("a.b.C"). */
  static boolean reserved(String name) {
    return name.startsWith("java.");
  }

  /**
   * The application loader's files define classes in these packages ("java.com.example"): has it ask {@link #installed}
   * for what the JDK lacks. A package the JDK has stays its own: what an app adds to {@code java.util} is not found.
   */
  static synchronized void claim(Collection<String> packages) {
    if (claimed) return;
    try {
      if (Jdk.PACKAGES.keySet().containsAll(packages)) return;
      Jdk.PARENT.set(SYSTEM, Jdk.bridge(Jdk.PARENT.get(SYSTEM), JavaPackages::installed));
      claimed = true;
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException(e);
    }
  }

  private static boolean claimed;

  private static final Map<String, ProtectionDomain> DOMAINS = new ConcurrentHashMap<>();

  /** A class from the JVM's class path, found as its application loader finds the others, or null. */
  private static Class<?> installed(String name) {
    try {
      Class<?> c = loaded(SYSTEM, name);
      if (c != null) return c;
      Object resource = Jdk.GET_RESOURCE.invoke(Jdk.PATH, name.replace('.', '/').concat(".class"));
      if (resource == null) return null;
      byte[] bytes = (byte[]) Jdk.GET_BYTES.invoke(resource);
      URL from = (URL) Jdk.CODE_SOURCE.invoke(resource);
      ProtectionDomain domain = DOMAINS.computeIfAbsent(from.toString(),
          u -> new ProtectionDomain(new CodeSource(from, (Certificate[]) null), null, SYSTEM, null));
      return define(SYSTEM, name, bytes, domain);
    } catch (InvocationTargetException e) {
      if (e.getCause() instanceof java.io.IOException) return null;
      throw unchecked(e.getCause());
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException(e);
    }
  }

  /** The class if {@link #define} has made it for {@code loader}, or null. */
  private static Class<?> loaded(ClassLoader loader, String name) throws ReflectiveOperationException {
    ClassLoader definer = (ClassLoader) Jdk.VALUE_GET.invoke(Jdk.DEFINERS, loader);
    return definer == null ? null : (Class<?>) DexLoading.FIND_LOADED.invoke(definer, name);
  }

  /** What {@code loader.defineClass} would do with a class whose name is {@link #reserved}; again: the first one. */
  static Class<?> define(ClassLoader loader, String name, byte[] bytes, ProtectionDomain domain) {
    try {
      Class<?> c = loaded(loader, name);
      if (c != null) return c;
      ClassLoader definer = (ClassLoader) Jdk.VALUE_GET.invoke(Jdk.DEFINERS, loader);
      if (definer == null) {
        ClassLoader made = Jdk.definer(loader);
        definer = (ClassLoader) Jdk.VALUE_PUT.invoke(Jdk.DEFINERS, loader, made);
        if (definer == null) definer = made;
      }
      try {
        c = (Class<?>) Jdk.DEFINE.invoke(null, definer, name, bytes, 0, bytes.length, domain, null);
      } catch (InvocationTargetException e) {
        c = e.getCause() instanceof LinkageError ? loaded(loader, name) : null;  // another thread's, meanwhile
        if (c == null) throw e;
      }
      Jdk.PUT.invoke(Jdk.UNSAFE, c, Jdk.CLASS_LOADER, loader);
      return c;
    } catch (InvocationTargetException e) {
      throw unchecked(e.getCause());
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException(e);
    }
  }

  @SuppressWarnings("unchecked")
  private static <X extends Throwable> RuntimeException unchecked(Throwable t) throws X {
    throw (X) t;
  }

  /** The JDK's own parts, opened when an app first has such a class: most have none. */
  private static final class Jdk {
    private static final String LOADERS = "jdk.internal.loader.", BUILTIN = "jdk/internal/loader/BuiltinClassLoader",
        BRIDGE = "jdk/internal/loader/ApksimBridge", FUNCTION = "Ljava/util/function/Function;";

    /** The JDK's packages, each with its loader: its loaders ask that one alone for a class of theirs. */
    static final Map<String, Object> PACKAGES;
    static final Constructor<?> PLATFORM, MADE;
    static final Object PATH, DEFINERS, UNSAFE;
    static final Field PARENT;
    static final Method GET_RESOURCE, GET_BYTES, CODE_SOURCE, DEFINE, VALUE_GET, VALUE_PUT, PUT;
    static final long CLASS_LOADER, LOADER_PARENT;

    static {
      try {
        Class<?> builtin = Class.forName(LOADERS + "BuiltinClassLoader");
        @SuppressWarnings("unchecked")
        Map<String, Object> packages = (Map<String, Object>) opened(builtin.getDeclaredField("packageToModule")).get(null);
        PACKAGES = packages;
        PLATFORM = opened(Class.forName(LOADERS + "ClassLoaders$PlatformClassLoader").getDeclaredConstructors()[0]);
        PARENT = opened(builtin.getDeclaredField("parent"));
        PATH = opened(builtin.getDeclaredField("ucp")).get(SYSTEM);
        GET_RESOURCE = opened(PATH.getClass().getDeclaredMethod("getResource", String.class));
        Class<?> resource = Class.forName(LOADERS + "Resource");
        GET_BYTES = opened(resource.getDeclaredMethod("getBytes"));
        CODE_SOURCE = opened(resource.getDeclaredMethod("getCodeSourceURL"));
        DEFINE = opened(ClassLoader.class.getDeclaredMethod("defineClass1", ClassLoader.class, String.class, byte[].class,
            int.class, int.class, ProtectionDomain.class, String.class));
        // Kept by the loader itself, so both go when the app drops it.
        Class<?> value = Class.forName(LOADERS + "ClassLoaderValue");
        DEFINERS = opened(value.getDeclaredConstructor()).newInstance();
        VALUE_GET = opened(value.getMethod("get", ClassLoader.class));
        VALUE_PUT = opened(value.getMethod("putIfAbsent", ClassLoader.class, Object.class));
        MADE = opened(MethodHandles.privateLookupIn(builtin, MethodHandles.lookup()).defineClass(bridgeClass())
            .getDeclaredConstructors()[0]);
        opened(Module.class.getDeclaredMethod("implAddOpensToAllUnnamed", String.class))
            .invoke(Object.class.getModule(), "jdk.internal.misc");
        Class<?> unsafe = Class.forName("jdk.internal.misc.Unsafe");
        UNSAFE = unsafe.getMethod("getUnsafe").invoke(null);
        PUT = unsafe.getMethod("putReference", Object.class, long.class, Object.class);
        CLASS_LOADER = (long) unsafe.getMethod("objectFieldOffset", Class.class, String.class)
            .invoke(UNSAFE, Class.class, "classLoader");
        LOADER_PARENT = (long) unsafe.getMethod("objectFieldOffset", Class.class, String.class)
            .invoke(UNSAFE, ClassLoader.class, "parent");
      } catch (ReflectiveOperationException e) {
        throw new ExceptionInInitializerError(e);
      }
    }

    private static <T extends java.lang.reflect.AccessibleObject> T opened(T member) {
      member.setAccessible(true);
      return member;
    }

    /** A platform loader that finds what its classes name as {@code loader} does. */
    static ClassLoader definer(ClassLoader loader) throws ReflectiveOperationException {
      ClassLoader made = (ClassLoader) PLATFORM.newInstance((Object) null);
      PARENT.set(made, bridge(null, name -> {
        try {
          return loader.loadClass(name);
        } catch (ClassNotFoundException e) {
          return null;
        }
      }));
      // What the JDK looks for with the loader of a class's module (ResourceBundle) is the app's too.
      PUT.invoke(UNSAFE, made, LOADER_PARENT, loader);
      return made;
    }

    static Object bridge(Object next, Function<String, Class<?>> find) throws ReflectiveOperationException {
      return MADE.newInstance(next, find);
    }

    /**
     * The JDK's loaders ask only one of their own class, whose constructor and methods are their package's:
     * <pre>
     * final class ApksimBridge extends BuiltinClassLoader {
     *   protected Class&lt;?&gt; loadClassOrNull(String name, boolean resolve) {
     *     return next != null &amp;&amp; !name.startsWith("java.") ? next.loadClassOrNull(name, resolve) : find.apply(name);
     *   }
     * }</pre>
     */
    private static byte[] bridgeClass() {
      ClassWriter w = new ClassWriter(0);
      w.visit(V21, ACC_FINAL | ACC_SUPER, BRIDGE, null, BUILTIN, null);
      w.visitField(ACC_PRIVATE | ACC_FINAL, "next", "L" + BUILTIN + ";", null, null).visitEnd();
      w.visitField(ACC_PRIVATE | ACC_FINAL, "find", FUNCTION, null, null).visitEnd();
      MethodVisitor m = w.visitMethod(0, "<init>", "(L" + BUILTIN + ";" + FUNCTION + ")V", null, null);
      m.visitCode();
      m.visitVarInsn(ALOAD, 0);
      m.visitLdcInsn("apksim-java-packages");
      m.visitInsn(ACONST_NULL);
      m.visitInsn(ACONST_NULL);
      m.visitMethodInsn(INVOKESPECIAL, BUILTIN, "<init>",
          "(Ljava/lang/String;L" + BUILTIN + ";Ljdk/internal/loader/URLClassPath;)V", false);
      m.visitVarInsn(ALOAD, 0);
      m.visitVarInsn(ALOAD, 1);
      m.visitFieldInsn(PUTFIELD, BRIDGE, "next", "L" + BUILTIN + ";");
      m.visitVarInsn(ALOAD, 0);
      m.visitVarInsn(ALOAD, 2);
      m.visitFieldInsn(PUTFIELD, BRIDGE, "find", FUNCTION);
      m.visitInsn(RETURN);
      m.visitMaxs(4, 3);
      m.visitEnd();
      m = w.visitMethod(ACC_PROTECTED, "loadClassOrNull", "(Ljava/lang/String;Z)Ljava/lang/Class;", null, null);
      m.visitCode();
      Label ask = new Label();
      m.visitVarInsn(ALOAD, 0);
      m.visitFieldInsn(GETFIELD, BRIDGE, "next", "L" + BUILTIN + ";");
      m.visitJumpInsn(IFNULL, ask);
      m.visitVarInsn(ALOAD, 1);
      m.visitLdcInsn("java.");
      m.visitMethodInsn(INVOKEVIRTUAL, "java/lang/String", "startsWith", "(Ljava/lang/String;)Z", false);
      m.visitJumpInsn(IFNE, ask);
      m.visitVarInsn(ALOAD, 0);
      m.visitFieldInsn(GETFIELD, BRIDGE, "next", "L" + BUILTIN + ";");
      m.visitVarInsn(ALOAD, 1);
      m.visitVarInsn(ILOAD, 2);
      m.visitMethodInsn(INVOKEVIRTUAL, BUILTIN, "loadClassOrNull", "(Ljava/lang/String;Z)Ljava/lang/Class;", false);
      m.visitInsn(ARETURN);
      m.visitLabel(ask);
      m.visitFrame(F_SAME, 0, null, 0, null);
      m.visitVarInsn(ALOAD, 0);
      m.visitFieldInsn(GETFIELD, BRIDGE, "find", FUNCTION);
      m.visitVarInsn(ALOAD, 1);
      m.visitMethodInsn(INVOKEINTERFACE, "java/util/function/Function", "apply", "(Ljava/lang/Object;)Ljava/lang/Object;", true);
      m.visitTypeInsn(CHECKCAST, "java/lang/Class");
      m.visitInsn(ARETURN);
      m.visitMaxs(3, 3);
      m.visitEnd();
      w.visitEnd();
      return w.toByteArray();
    }
  }
}
