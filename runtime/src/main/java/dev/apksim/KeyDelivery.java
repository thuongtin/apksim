package dev.apksim;

import android.view.InputEvent;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewRootImpl;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * Keys to a window as a device delivers them: through ViewRootImpl's input stages, not straight to the views. What the
 * views leave is the stages' work, and an app counts on it: Tab, Shift+Tab and the arrows move the focus between views
 * (a TV app's remote, the next field of a form), Ctrl+A, Ctrl+Z and the like reach the focused view as shortcuts, Ctrl+Tab
 * goes to the next keyboard cluster, and View.OnUnhandledKeyEventListener hears of a key nobody took. Before the views,
 * View.onKeyPreIme sees it, and leaving touch mode may use it up ({@link TouchMode}). Compose moves its own focus, so
 * only apps with views missed this.
 *
 * <p>Delivered to the views directly, as all keys once were, when the stages would drop the key or have no part in it:
 * <ul>
 *   <li>a window without the window focus. A device never picks one; here a snapshot run's activity keeps the focus
 *       while a dialog is on top ({@code Host.keyTarget}).
 *   <li>Back in an app opted in to platform back. Its callback has had it before ({@code Host.dispatchPredictiveBack},
 *       a test run's {@code ShadowSimDecorView}), and the stages would cancel what is left of it.
 *   <li>{@code -Dapksim.touchMode=false}: the stages would leave touch mode.
 * </ul>
 */
final class KeyDelivery {
  private KeyDelivery() {}

  /** Null once it was found missing (another framework level): keys go to the views directly from then on. */
  private static Method enqueue = find();

  private static Method find() {
    try {
      Method m = ViewRootImpl.class.getDeclaredMethod("enqueueInputEvent", InputEvent.class,
          Class.forName("android.view.InputEventReceiver", false, ViewRootImpl.class.getClassLoader()), int.class, boolean.class);
      m.setAccessible(true);
      return m;
    } catch (ReflectiveOperationException | RuntimeException e) {
      System.err.println("[apksim] keys go straight to the views, without focus navigation and shortcuts: " + e);
      return null;
    }
  }

  /** Main thread. ROOT's window gets K, wholly handled on return; what the app throws comes out as it is. */
  static void deliver(View root, KeyEvent k) {
    ViewRootImpl vri = root.getViewRootImpl();
    if (enqueue == null || !TouchMode.on() || vri == null || !root.hasWindowFocus() || platformBack(vri, k)) {
      if (!TouchMode.key(root, k)) root.dispatchKeyEvent(k);
      return;
    }
    boolean touch = root.isInTouchMode();
    try {
      enqueue.invoke(vri, k, null, 0, true);
    } catch (InvocationTargetException e) {
      KeyDelivery.<RuntimeException>rethrow(e.getCause());
    } catch (IllegalAccessException e) {
      throw new IllegalStateException(e);
    }
    if (touch && !root.isInTouchMode()) TouchMode.left();
  }

  private static boolean platformBack(ViewRootImpl vri, KeyEvent k) {
    return k.getKeyCode() == KeyEvent.KEYCODE_BACK && vri.getOnBackInvokedDispatcher().isOnBackInvokedCallbackEnabled();
  }

  @SuppressWarnings("unchecked")
  private static <T extends Throwable> void rethrow(Throwable t) throws T {
    throw (T) t;
  }
}
