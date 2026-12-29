// The shared-JVM plugin (scripts/shared-jvm) reaches package-private and hidden members by reflection, so javac accepts
// a signature that no longer exists and the second app dies when it first opens an activity. This reads the plugin's
// sources with javac and looks every such member up in the built runtime:
//   java scripts/shared-jvm-signatures.java RUNTIME_CLASSPATH COMPILE_CLASSPATH SOURCE...
// It covers FixturePair's method() and field(), GuestPackage's set(), and Class.get[Declared]Method, Field and
// Constructor with a literal name. A member on a receiver's getClass() or on a class of the app is only counted.

import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.*;
import javax.lang.model.element.Element;
import javax.lang.model.type.TypeMirror;
import javax.tools.*;

class SharedJvmSignatures {
  static Trees trees;
  static javax.lang.model.util.Types types;
  static javax.lang.model.util.Elements elements;
  static ClassLoader runtime;
  static int checked, dynamic;
  static final List<String> failures = new ArrayList<>();

  /** A class expression whose class is only known while the plugin runs. */
  static final class Dynamic extends RuntimeException {}

  public static void main(String[] args) throws Exception {
    List<URL> urls = new ArrayList<>();
    for (String entry : args[0].split(File.pathSeparator)) {
      if (!entry.isEmpty()) urls.add(new File(entry).toURI().toURL());
    }
    runtime = new URLClassLoader(urls.toArray(URL[]::new), ClassLoader.getPlatformClassLoader());
    JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
    var diagnostics = new DiagnosticCollector<JavaFileObject>();
    var files = compiler.getStandardFileManager(diagnostics, null, null);
    var task = (JavacTask) compiler.getTask(null, files, diagnostics, List.of("--release", "22", "-cp", args[1]), null,
        files.getJavaFileObjects(Arrays.copyOfRange(args, 2, args.length)));
    var units = task.parse();
    task.analyze();
    for (var d : diagnostics.getDiagnostics()) {
      if (d.getKind() == Diagnostic.Kind.ERROR) failures.add(d.toString());
    }
    trees = Trees.instance(task);
    types = task.getTypes();
    elements = task.getElements();
    if (failures.isEmpty()) {
      for (CompilationUnitTree unit : units) {
        new TreePathScanner<Void, Void>() {
          @Override public Void visitMethodInvocation(MethodInvocationTree call, Void unused) {
            check(call, getCurrentPath());
            return super.visitMethodInvocation(call, unused);
          }
        }.scan(unit, null);
      }
    }
    failures.forEach(System.out::println);
    if (failures.isEmpty() && checked == 0) failures.add("no reflective lookup found");
    System.out.println("shared-jvm signatures: " + checked + " checked, " + dynamic + " known only at run time, "
        + failures.size() + " failed");
    System.exit(failures.isEmpty() ? 0 : 1);
  }

  static void check(MethodInvocationTree call, TreePath path) {
    ExpressionTree select = call.getMethodSelect();
    List<? extends ExpressionTree> a = call.getArguments();
    String kind;
    ExpressionTree owner;
    String name = null;
    List<? extends ExpressionTree> parameters = List.of();
    if (select instanceof IdentifierTree id) {
      String helper = id.getName().toString();
      if (helper.equals("method") && a.size() >= 2) {
        kind = "getDeclaredMethod";
        parameters = a.subList(2, a.size());
      } else if (helper.equals("field") && a.size() == 3 || helper.equals("set") && a.size() == 4) {
        kind = "getDeclaredField";
      } else {
        return;
      }
      owner = a.get(0);
      name = literal(a.get(1));
    } else if (select instanceof MemberSelectTree member) {
      kind = member.getIdentifier().toString();
      owner = member.getExpression();
      if (kind.equals("getDeclaredConstructor") || kind.equals("getConstructor")) {
        name = "<init>";
        parameters = a;
      } else if (kind.matches("get(Declared)?(Method|Field)") && !a.isEmpty()) {
        name = literal(a.get(0));
        parameters = a.subList(1, a.size());
      }
    } else {
      return;
    }
    if (name == null) return;  // the helpers' own bodies, whose name is a parameter
    String where = path.getCompilationUnit().getSourceFile().getName().replaceAll(".*/", "") + ":"
        + path.getCompilationUnit().getLineMap().getLineNumber(
            trees.getSourcePositions().getStartPosition(path.getCompilationUnit(), call));
    try {
      Class<?> type = resolve(owner, path);
      Class<?>[] wanted = new Class<?>[parameters.size()];
      for (int i = 0; i < wanted.length; i++) wanted[i] = resolve(parameters.get(i), path);
      switch (kind) {
        case "getDeclaredMethod" -> type.getDeclaredMethod(name, wanted);
        case "getMethod" -> type.getMethod(name, wanted);
        case "getDeclaredField" -> type.getDeclaredField(name);
        case "getField" -> type.getField(name);
        case "getDeclaredConstructor" -> type.getDeclaredConstructor(wanted);
        default -> type.getConstructor(wanted);
      }
      checked++;
    } catch (Dynamic e) {
      dynamic++;
    } catch (Exception | LinkageError e) {
      failures.add(where + ": " + e);
    }
  }

  static String literal(ExpressionTree tree) {
    return tree instanceof LiteralTree l && l.getValue() instanceof String s ? s : null;
  }

  /** The class that a {@code Class} expression names. */
  static Class<?> resolve(ExpressionTree tree, TreePath path) throws ClassNotFoundException {
    if (tree instanceof MemberSelectTree member && member.getIdentifier().contentEquals("class")) {
      return load(trees.getTypeMirror(TreePath.getPath(path.getCompilationUnit(), member.getExpression())));
    }
    if (tree instanceof MethodInvocationTree call) {
      ExpressionTree select = call.getMethodSelect();
      if (select instanceof IdentifierTree id && id.getName().contentEquals("runtime")) {
        String name = literal(call.getArguments().get(0));
        if (name != null) return Class.forName(name, false, runtime);
      }
      if (select instanceof MemberSelectTree member) {
        switch (member.getIdentifier().toString()) {
          case "arrayType" -> { return resolve(member.getExpression(), path).arrayType(); }
          case "getSuperclass" -> { return resolve(member.getExpression(), path).getSuperclass(); }
          case "getClass", "asSubclass", "loadClass" -> throw new Dynamic();
          default -> {}
        }
      }
    }
    if (tree instanceof IdentifierTree) {
      Element element = trees.getElement(TreePath.getPath(path.getCompilationUnit(), tree));
      TreePath declared = element == null ? null : trees.getPath(element);
      if (declared != null && declared.getLeaf() instanceof VariableTree v && v.getInitializer() != null) {
        return resolve(v.getInitializer(), declared);
      }
    }
    throw new IllegalStateException("cannot tell which class `" + tree + "` is: name it with runtime(\"...\") or .class");
  }

  static Class<?> load(TypeMirror type) throws ClassNotFoundException {
    return switch (type.getKind()) {
      case BOOLEAN -> boolean.class;
      case BYTE -> byte.class;
      case CHAR -> char.class;
      case SHORT -> short.class;
      case INT -> int.class;
      case LONG -> long.class;
      case FLOAT -> float.class;
      case DOUBLE -> double.class;
      case VOID -> void.class;
      case ARRAY -> load(((javax.lang.model.type.ArrayType) type).getComponentType()).arrayType();
      default -> Class.forName(elements.getBinaryName(
          (javax.lang.model.element.TypeElement) types.asElement(type)).toString(), false, runtime);
    };
  }
}
