package dev.apksim.dex;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * What the translator may ask about the classes of the whole app, which one DEX file does not hold: R8 puts a class
 * and its superclass or interfaces in different files (classes4.dex and classes9.dex). {@code null} means the class is
 * not the app's (the framework, a library on the class path).
 */
public interface Hierarchy {
  /**
   * A class's superclass (null for none), its listed interfaces, and whether it declares the method
   * {@code name + descriptor} itself.
   */
  record Shape(String superclass, String[] interfaces, boolean declares) {}

  Shape of(String internalName, String methodName, String descriptor);

  /**
   * The {@link Enum#name()} of the constant an enum's static field holds, or null: not the app's enum (whose fields then
   * have the constants' names), or its code does not tell.
   */
  String enumConstant(String internalName, String field, String fieldType);

  /** Whether a class lists another as its member (DEX's MemberClasses); null: it is not the app's. */
  Boolean listsMember(String internalName, String member);

  /** Where a class is defined: its DEX file and its index there. */
  record Definition(DexFile dex, int index) {}

  /** What the app's DEX files say, given where each class is (by internal name; null for one that is not the app's). */
  static Hierarchy of(Function<String, Definition> classes) {
    return new Hierarchy() {
      @Override
      public Shape of(String cls, String name, String desc) {
        Definition at = classes.apply(cls);
        if (at == null) return null;
        DexFile dex = at.dex();
        return new Shape(dex.superclassOf(at.index()), dex.interfacesOf(at.index()), dex.declaresMethod(at.index(), name, desc));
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
    };
  }

  /** One app over several DEX files, the first with a class winning, as on Android. */
  static Hierarchy of(List<DexFile> dexes) {
    Map<String, Definition> where = new HashMap<>();
    for (DexFile dex : dexes) {
      for (int i = 0; i < dex.classDefsSize; i++) {
        String type = dex.className(i);
        where.putIfAbsent(type.substring(1, type.length() - 1), new Definition(dex, i));
      }
    }
    return of(where::get);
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
