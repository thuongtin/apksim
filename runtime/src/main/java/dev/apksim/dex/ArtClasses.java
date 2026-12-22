package dev.apksim.dex;

import java.util.function.Function;

/**
 * App code's questions about how a class is nested, with ART's answers (translator-and-caches.md). ART goes by what the
 * class says of itself. The JVM wants the outer class to list it too, which minifiers strip, and throws
 * IncompatibleClassChangeError from each of these methods and from its own reflection. {@link ClassTranslator} writes a
 * class its outer one does not list as a top-level class, and what the DEX file says of it is read here.
 */
public final class ArtClasses {
  private ArtClasses() {}

  /** Where a class was defined, or null: not the app's. */
  private static volatile Function<Class<?>, Hierarchy.Definition> definitions = c -> null;

  public static void definitions(Function<Class<?>, Hierarchy.Definition> f) {
    definitions = f;
  }

  private static final DexFile.Membership NONE = new DexFile.Membership(null, null);
  private static final ClassValue<DexFile.Membership> MEMBERSHIPS = new ClassValue<>() {
    @Override
    protected DexFile.Membership computeValue(Class<?> c) {
      Hierarchy.Definition at = definitions.apply(c);
      DexFile.Membership m = at == null ? null : at.dex().membership(at.index());
      return m == null ? NONE : m;
    }
  };

  public static Class<?> getDeclaringClass(Class<?> c) {
    // (Of a local or anonymous class the JVM asks the outer one as well, whose DEX list never has them.)
    if (c.isArray() || c.isPrimitive() || c.isAnonymousClass() || c.isLocalClass()) return null;
    Class<?> listed = c.getDeclaringClass();
    if (listed != null || c.getClassLoader() == null) return listed;
    String outer = MEMBERSHIPS.get(c).outer();
    if (outer == null) return null;
    try {
      return Class.forName(outer.replace('/', '.'), false, c.getClassLoader());
    } catch (ClassNotFoundException e) {
      NoClassDefFoundError error = new NoClassDefFoundError(outer);
      error.initCause(e);
      throw error;
    }
  }

  public static Class<?> getEnclosingClass(Class<?> c) {
    return c.isAnonymousClass() || c.isLocalClass() ? c.getEnclosingClass() : getDeclaringClass(c);
  }

  public static boolean isMemberClass(Class<?> c) {
    return getDeclaringClass(c) != null;
  }

  public static String getSimpleName(Class<?> c) {
    if (c.isArray()) return getSimpleName(c.getComponentType()) + "[]";
    if (c.isAnonymousClass() || c.isLocalClass() || c.getClassLoader() == null || c.getDeclaringClass() != null) {
      return c.getSimpleName();
    }
    String name = MEMBERSHIPS.get(c).name();
    return name != null ? name : c.getSimpleName();
  }

  public static String getCanonicalName(Class<?> c) {
    if (c.isArray()) {
      String of = getCanonicalName(c.getComponentType());
      return of == null ? null : of + "[]";
    }
    if (c.isAnonymousClass() || c.isLocalClass()) return null;
    Class<?> outer = getDeclaringClass(c);
    if (outer == null) return c.getName();
    String of = getCanonicalName(outer);
    return of == null ? null : of + "." + getSimpleName(c);
  }
}
