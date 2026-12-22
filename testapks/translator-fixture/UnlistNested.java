import java.nio.file.*;
import java.util.*;
import org.objectweb.asm.*;
import org.objectweb.asm.commons.*;

/**
 * build.sh: strips classes from fixture.Nested's list of its members (all but Listed and Renamed) and names Renamed
 * fixture.Elsewhere, the shapes minifiers leave.
 */
public class UnlistNested {
  public static void main(String[] a) throws Exception {
    Remapper names = new Remapper() {
      @Override
      public String map(String name) {
        return name.equals("fixture/Nested$Renamed") ? "fixture/Elsewhere" : name;
      }

      @Override
      public String mapInnerClassName(String name, String owner, String inner) {
        return inner; // its simple name stays, as an annotation's string does
      }
    };
    List<Path> files;
    try (var st = Files.list(Path.of(a[0], "fixture"))) {
      files = st.toList();
    }
    for (Path p : files) {
      ClassReader cr = new ClassReader(Files.readAllBytes(p));
      ClassWriter cw = new ClassWriter(0);
      boolean outer = cr.getClassName().equals("fixture/Nested");
      cr.accept(new ClassVisitor(Opcodes.ASM9, new ClassRemapper(cw, names)) {
        @Override
        public void visitInnerClass(String name, String owner, String inner, int access) {
          if (outer && !name.endsWith("$Listed") && !name.endsWith("$Renamed")) return;
          super.visitInnerClass(name, owner, inner, access);
        }
      }, 0);
      Files.delete(p);
      Files.write(Path.of(a[0], names.map(cr.getClassName()) + ".class"), cw.toByteArray());
    }
  }
}
