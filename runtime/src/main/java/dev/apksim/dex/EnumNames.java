package dev.apksim.dex;

import java.util.function.Function;
import java.util.function.Predicate;

/**
 * The name an enum's constant was constructed with, from the static field that holds it. A DEX annotation names an
 * enum constant by its field, which ART reads; a JVM class file names it by {@link Enum#name()}, which the JVM looks
 * up. They are the same word in javac's output, and not after R8: it renames the fields (`b`) and leaves the names
 * ("STRING"), and one constant's new field can even be another's name.
 *
 * <p>The answer is read from the enum's static initializer, which makes each constant in straight-line code:
 * {@code new-instance}, a constructor that hands the name on to {@code Enum.<init>}, {@code sput-object}.
 */
final class EnumNames {
  /** A constant's own class calls the enum's constructor, which calls Enum's; R8 may leave a bridge in between. */
  private static final int MAX_DEPTH = 8;

  /** An object the code made: a constant once a constructor gave it a name. */
  private static final class Made {
    String name;
  }

  private final DexFile dex;
  /** The app's classes, in any of its DEX files: a constant's own class can be in another one than the enum. */
  private final Function<String, Hierarchy.Definition> classes;

  private EnumNames(DexFile dex, Function<String, Hierarchy.Definition> classes) {
    this.dex = dex;
    this.classes = classes;
  }

  /** The name of the constant that a static field of the enum holds, or null: not the app's, or the code does not tell. */
  static String of(Function<String, Hierarchy.Definition> classes, String internalName, String field, String fieldType) {
    Hierarchy.Definition at = classes.apply(internalName);
    if (at == null) return null;
    DexFile dex = at.dex();
    int def = at.index(), code = dex.codeOf(def, "<clinit>", "()V");
    if (code == 0) return null;
    String type = dex.className(def);
    return new EnumNames(dex, classes).run(code, new Object[dex.u16(code)], null, f ->
        f.name().equals(field) && f.owner().equals(type) && f.type().equals(fieldType), 0);
  }

  /**
   * Follows the code from its start as far as it goes in one line, keeping what is known of each register: a String, a
   * {@link Made}, or null. In a static initializer, the name of what is last stored in the {@code wanted} field; in a
   * constructor of {@code self}, the name it hands to the constructor it calls on itself.
   */
  private String run(int code, Object[] regs, Made self, Predicate<DexFile.FieldRef> wanted, int depth) {
    String found = null;
    int units = dex.i32(code + 12), base = code + 16;
    for (int pc = 0, steps = 0; pc >= 0 && pc < units && steps < units; steps++) {
      int at = base + pc * 2;
      int unit = dex.u16(at);
      int op = unit & 0xff, a = unit >>> 8;
      switch (op) {
        case 0x07 -> regs[a & 0xf] = regs[a >>> 4]; // move-object
        case 0x08 -> regs[a] = regs[dex.u16(at + 2)];
        case 0x09 -> regs[dex.u16(at + 2)] = regs[dex.u16(at + 4)];
        case 0x1a -> regs[a] = dex.string(dex.u16(at + 2));
        case 0x1b -> regs[a] = dex.string(dex.i32(at + 2));
        case 0x1f -> { } // check-cast leaves the register as it is
        case 0x22 -> regs[a] = new Made();
        case 0x28 -> { // goto: straight on, elsewhere
          pc += (byte) a;
          continue;
        }
        case 0x29 -> {
          pc += (short) dex.u16(at + 2);
          continue;
        }
        case 0x2a -> {
          pc += dex.i32(at + 2);
          continue;
        }
        case 0x69 -> { // sput-object
          if (wanted != null && wanted.test(dex.field(dex.u16(at + 2)))) found = regs[a] instanceof Made m ? m.name : null;
        }
        case 0x70, 0x76 -> { // invoke-direct
          DexFile.MethodRef m = dex.method(dex.u16(at + 2));
          if (m.name().equals("<init>")) {
            Object[] args = args(regs, at, unit, op == 0x76);
            if (args.length > 0 && args[0] instanceof Made made) {
              String name = nameGiven(m, args, depth);
              if (made == self) return name;
              made.name = name;
            }
          }
        }
        // A way that depends on a value, or the end: what is known holds only up to here.
        case 0x0e, 0x0f, 0x10, 0x11, 0x27, 0x2b, 0x2c, 0x32, 0x33, 0x34, 0x35, 0x36, 0x37, 0x38, 0x39, 0x3a, 0x3b, 0x3c, 0x3d -> {
          return found;
        }
        default -> forget(regs, op, a, at);
      }
      int len = ClassHash.unitsOf(op);
      if (len == 0) return found;
      pc += len;
    }
    return found;
  }

  /** The name a constructor hands on to {@code Enum.<init>(name, ordinal)} for these arguments, or null. */
  private String nameGiven(DexFile.MethodRef init, Object[] args, int depth) {
    if (depth >= MAX_DEPTH) return null;
    // A constructor the class only inherits is a superclass's (Hierarchy.constructorOwner).
    String owner = init.ownerInternal();
    Hierarchy.Definition at = null;
    for (int up = 0; up < MAX_DEPTH; up++) {
      if (owner.equals("java/lang/Enum")) return args.length > 1 && args[1] instanceof String s ? s : null;
      at = classes.apply(owner);
      if (at == null) return null;
      if (at.dex().declaresMethod(at.index(), "<init>", init.descriptor())) break;
      owner = at.dex().superclassOf(at.index());
      if (owner == null) return null;
    }
    int code = at.dex().codeOf(at.index(), "<init>", init.descriptor());
    if (code == 0) return null;
    // The arguments are a method's last registers.
    Object[] regs = new Object[at.dex().u16(code)];
    System.arraycopy(args, 0, regs, regs.length - args.length, args.length);
    return new EnumNames(at.dex(), classes).run(code, regs, (Made) args[0], null, depth + 1);
  }

  /** The registers an invoke passes, a long's or double's two each. */
  private Object[] args(Object[] regs, int at, int unit, boolean range) {
    int n = range ? unit >>> 8 : unit >>> 12, first = dex.u16(at + 4);
    Object[] out = new Object[n];
    for (int i = 0; i < n; i++) {
      out[i] = regs[range ? first + i : i == 4 ? unit >>> 8 & 0xf : first >>> 4 * i & 0xf];
    }
    return out;
  }

  /** Drops what was known of the registers an instruction writes. */
  private void forget(Object[] regs, int op, int a, int at) {
    int reg;
    if (op == 0x03 || op == 0x06) reg = dex.u16(at + 2);
    else if (op == 0x01 || op == 0x04 || op == 0x12 || op == 0x20 || op == 0x21 || op == 0x23 || op >= 0x52 && op <= 0x58
        || op >= 0x7b && op <= 0x8f || op >= 0xb0 && op <= 0xd7) reg = a & 0xf;
    else if (op == 0x02 || op == 0x05 || op >= 0x0a && op <= 0x0d || op >= 0x13 && op <= 0x1c || op >= 0x2d && op <= 0x31
        || op >= 0x44 && op <= 0x4a || op >= 0x60 && op <= 0x66 || op >= 0x90 && op <= 0xaf || op >= 0xd8 && op <= 0xe2
        || op == 0xfe || op == 0xff) reg = a;
    else return; // writes no register
    regs[reg] = null;
    boolean wide = op >= 0x04 && op <= 0x06 || op == 0x0b || op >= 0x16 && op <= 0x19 || op == 0x45 || op == 0x53 || op == 0x61
        || op >= 0x7b && op <= 0xcf; // arithmetic, of any type
    if (wide && reg + 1 < regs.length) regs[reg + 1] = null;
  }
}
