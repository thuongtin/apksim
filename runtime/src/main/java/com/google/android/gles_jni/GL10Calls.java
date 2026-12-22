package com.google.android.gles_jni;

import android.opengl.GLES20;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import javax.microedition.khronos.opengles.GL;
import javax.microedition.khronos.opengles.GL10;
import javax.microedition.khronos.opengles.GL10Ext;
import javax.microedition.khronos.opengles.GL11;
import javax.microedition.khronos.opengles.GL11Ext;
import javax.microedition.khronos.opengles.GL11ExtensionPack;

/**
 * What {@link EGLContextImpl#getGL()} answers: every interface the framework's GLImpl has (that class cannot load here:
 * its initializer is a native nothing implements). A call OpenGL ES 2 has too, also under an {@code OES} name, goes to
 * {@link GLES20}, so it reaches the context there is. What only ES 1 has (matrices, lights, client arrays, fixed-point
 * values) is accepted, answers 0, and draws nothing, also in an ES 1 context, which ANGLE has.
 */
final class GL10Calls implements InvocationHandler {
  private static final Class<?>[] INTERFACES =
      {GL10.class, GL10Ext.class, GL11.class, GL11Ext.class, GL11ExtensionPack.class};
  /** What ES 2's glEnable takes: any other capability of ES 1's (GL_TEXTURE_2D, GL_LIGHTING) is an error there. */
  private static final Set<Integer> ES2_CAPABILITIES = Set.of(GLES20.GL_BLEND, GLES20.GL_CULL_FACE,
      GLES20.GL_DEPTH_TEST, GLES20.GL_DITHER, GLES20.GL_POLYGON_OFFSET_FILL, GLES20.GL_SAMPLE_ALPHA_TO_COVERAGE,
      GLES20.GL_SAMPLE_COVERAGE, GLES20.GL_SCISSOR_TEST, GLES20.GL_STENCIL_TEST);
  /** Each interface method's own in GLES20, empty for one only ES 1 has. */
  private static final ConcurrentHashMap<Method, Optional<Method>> SHARED = new ConcurrentHashMap<>();

  private GL10Calls() {}

  static GL make() {
    return (GL) Proxy.newProxyInstance(GL10Calls.class.getClassLoader(), INTERFACES, new GL10Calls());
  }

  @Override
  public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
    if (method.getDeclaringClass() == Object.class) {
      switch (method.getName()) {
        case "equals": return proxy == args[0];
        case "hashCode": return System.identityHashCode(proxy);
        default: return "GL10@" + Integer.toHexString(System.identityHashCode(proxy));
      }
    }
    Method shared = SHARED.computeIfAbsent(method, GL10Calls::shared).orElse(null);
    if (shared == null || !contextTakes(method.getName(), args)) return zero(method.getReturnType());
    try {
      return shared.invoke(null, args);
    } catch (InvocationTargetException e) {
      throw e.getCause();
    }
  }

  private static Optional<Method> shared(Method method) {
    String name = method.getName();
    if (name.endsWith("OES")) name = name.substring(0, name.length() - 3);
    try {
      Method m = GLES20.class.getMethod(name, method.getParameterTypes());
      return m.getReturnType() == method.getReturnType() ? Optional.of(m) : Optional.empty();
    } catch (NoSuchMethodException onlyEs1) {
      return Optional.empty();
    }
  }

  /** False for a call of ES 1's that the context, an ES 2 one, has by name and refuses: ES 1 leaves no error there. */
  private static boolean contextTakes(String name, Object[] args) {
    switch (name) {
      case "glEnable":
      case "glDisable":
      case "glIsEnabled":
        return ES2_CAPABILITIES.contains((Integer) args[0]) || es1Context();
      case "glDrawArrays":
      case "glDrawElements":  // without a program: ES 1's own drawing, from client arrays
        if (es1Context()) return true;
        int[] program = new int[1];
        GLES20.glGetIntegerv(GLES20.GL_CURRENT_PROGRAM, program, 0);
        return program[0] != 0;
      default:
        return true;
    }
  }

  /** Whether the current context is an OpenGL ES 1 one: "OpenGL ES-CM 1.1" by the specification, ANGLE's "OpenGL ES 1.1.0". */
  private static boolean es1Context() {
    String version = GLES20.glGetString(GLES20.GL_VERSION);
    return version != null && (version.startsWith("OpenGL ES-C") || version.startsWith("OpenGL ES 1."));
  }

  private static Object zero(Class<?> type) {
    if (type == int.class) return 0;
    if (type == boolean.class) return false;
    return null;  // void, String
  }
}
