package dev.apksim.dex;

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

  /** One DEX file's view: what the translator knew before the app's other files were consulted. */
  static Hierarchy of(DexFile dex) {
    return new Hierarchy() {
      @Override
      public Shape of(String cls, String name, String desc) {
        int def = dex.classDefIndex(cls);
        return def < 0 ? null : new Shape(dex.superclassOf(def), dex.interfacesOf(def), dex.declaresMethod(def, name, desc));
      }

      @Override
      public String enumConstant(String cls, String field, String fieldType) {
        int def = dex.classDefIndex(cls);
        return def < 0 ? null : dex.enumConstant(def, field, fieldType);
      }
    };
  }
}
