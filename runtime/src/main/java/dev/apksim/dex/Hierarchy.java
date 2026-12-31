package dev.apksim.dex;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * What the translator may ask about the classes of the whole app, which one DEX file does not hold: R8 puts a class
 * and its superclass or interfaces in different files (classes4.dex and classes9.dex). {@code null} means the class is
 * not the app's (the framework, a library on the class path).
 */
public interface Hierarchy {
  /**
   * A class's superclass (null for none), its listed interfaces, the access flags of the method
   * {@code name + descriptor} if it declares that itself, else -1, and whether that method is a plain wrapper of
   * {@code System.nanoTime()} ({@link DexFile#wrapsNanoTime}). A descriptor that is a type asks about a field instead.
   * {@code isPublic} is the class's own flag in the DEX file.
   */
  record Shape(String superclass, String[] interfaces, int access, boolean wrapsNanoTime, boolean isPublic) {
    /** Class definition {@code def} of {@code dex}. */
    public static Shape of(DexFile dex, int def, String member, String descriptor) {
      boolean isPublic = (dex.classAccess(def) & 0x1) != 0;
      if (descriptor.charAt(0) != '(') {
        return new Shape(dex.superclassOf(def), dex.interfacesOf(def), dex.fieldAccess(def, member, descriptor), false,
            isPublic);
      }
      DexFile.Declaration method = dex.declared(def, member, descriptor);
      return new Shape(dex.superclassOf(def), dex.interfacesOf(def), method == null ? -1 : method.access(),
          method != null && dex.wrapsNanoTime(method, descriptor), isPublic);
    }

    public boolean declares() {
      return access >= 0;
    }
  }

  Shape of(String internalName, String member, String descriptor);

  /**
   * The {@link Enum#name()} of the constant an enum's static field holds, or null: not the app's enum (whose fields then
   * have the constants' names), or its code does not tell.
   */
  String enumConstant(String internalName, String field, String fieldType);

  /** Whether a class lists another as its member (DEX's MemberClasses); null: it is not the app's. */
  Boolean listsMember(String internalName, String member);

  /** Whether the app defines a class of this name. The class cache keeps no note of this question, or of the next. */
  boolean isApps(String internalName);

  /**
   * Whether the runtime or the framework has a class of this name too, which is then the one that is loaded: APKs carry
   * stubs of platform classes ({@code android.app.AppComponentFactory}), some without a constructor.
   */
  boolean isRuntimes(String internalName);

  /**
   * The class whose constructor runs when app code calls {@code internalName.<init>} with this descriptor. ART looks in the
   * superclasses too, as for any other method, and optimizers leave out a constructor that only passes its arguments on;
   * HotSpot wants the class the call names to declare it (NoSuchMethodError).
   */
  default String constructorOwner(String internalName, String descriptor) {
    String c = internalName;
    for (int depth = 0; isApps(c); depth++) {
      Shape s = of(c, "<init>", descriptor);
      if (s == null || s.superclass() == null || depth == 64) return internalName;
      if (s.declares()) return c;
      if (isRuntimes(c)) return c;
      c = s.superclass();
    }
    // The framework's, whose constructors are not read here. Object has one: any other is nowhere, and the error then
    // names the class the call does.
    return "java/lang/Object".equals(c) && !"()V".equals(descriptor) ? internalName : c;
  }

  /** Where a class is defined: its DEX file and its index there. */
  record Definition(DexFile dex, int index) {}

  /** What the app's DEX files say, given where each class is (by internal name; null for one that is not the app's). */
  static Hierarchy of(Function<String, Definition> classes) {
    return of(classes, cls -> false);
  }

  /** The same, given which classes the runtime has too ({@link #isRuntimes}). */
  static Hierarchy of(Function<String, Definition> classes, Predicate<String> runtimes) {
    return new Hierarchy() {
      @Override
      public Shape of(String cls, String name, String desc) {
        Definition at = classes.apply(cls);
        if (at == null) return null;
        return Shape.of(at.dex(), at.index(), name, desc);
      }

      @Override
      public String enumConstant(String cls, String field, String fieldType) {
        return EnumNames.of(classes, cls, field, fieldType);
      }

      @Override
      public Boolean listsMember(String cls, String member) {
        Definition at = classes.apply(cls);
        return at == null ? null : at.dex().listsMember(at.index(), member);
      }

      @Override
      public boolean isApps(String cls) {
        return classes.apply(cls) != null;
      }

      @Override
      public boolean isRuntimes(String cls) {
        return runtimes.test(cls);
      }
    };
  }

  /** One app over several DEX files, the first with a class winning, as on Android. */
  static Hierarchy of(List<DexFile> dexes) {
    return of(dexes, cls -> false);
  }

  /** The same, given which classes the runtime has too ({@link #isRuntimes}). */
  static Hierarchy of(List<DexFile> dexes, Predicate<String> runtimes) {
    Map<String, Definition> where = new HashMap<>();
    for (DexFile dex : dexes) {
      for (int i = 0; i < dex.classDefsSize; i++) {
        String type = dex.className(i);
        where.putIfAbsent(type.substring(1, type.length() - 1), new Definition(dex, i));
      }
    }
    return of(where::get, runtimes);
  }

  /** One DEX file's view: what the translator knew before the app's other files were consulted. */
  static Hierarchy of(DexFile dex) {
    return of(cls -> {
      int def = dex.classDefIndex(cls);
      return def < 0 ? null : new Definition(dex, def);
    });
  }

  /** Nothing known of any class. */
  static Hierarchy none() {
    return of(cls -> null);
  }
}
