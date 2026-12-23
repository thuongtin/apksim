package dev.apksim;

import android.os.FileObserver;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.RealObject;

/**
 * FileObserver as the framework has it, over inotify (native/fileobserver.c). Robolectric's is the JDK's WatchService,
 * which knows a file made, changed and deleted, and on a Mac looks every two seconds. An app that asked for a rename or a
 * finished write alone (androidx.datastore between processes, a download folder) got an IllegalArgumentException from
 * startWatching, one that watched a folder that was not there yet a NoSuchFileException, and both crashed.
 */
@Implements(FileObserver.class)
public class ShadowSimFileObserver {
  private static volatile int queue = -1;

  /** Opened by the first watch, not as the class loads: an app that only has an observer pays nothing. */
  private static synchronized int queue() {
    if (queue >= 0) return queue;
    try {
      ElfLoader.loadShim();
      queue = nativeQueue();
    } catch (java.io.IOException | UnsatisfiedLinkError e) {
      System.err.println("[apksim] FileObserver: files are not watched: " + e);
    }
    ShadowSimFileObserver.class.notifyAll();
    return queue;
  }

  private static synchronized int awaitQueue() throws InterruptedException {
    while (queue < 0) ShadowSimFileObserver.class.wait();
    return queue;
  }

  private static native int nativeQueue();
  private static native int nativeAdd(int fd, byte[] path, int mask);
  private static native void nativeRemove(int fd, int wd);
  private static native int nativeRead(int fd, byte[] into);

  /** The one thread all of a process's observers are called on. */
  @Implements(className = "android.os.FileObserver$ObserverThread", isInAndroidSdk = false)
  public static class ShadowSimObserverThread {
    @RealObject private Thread self;

    @Implementation
    protected int init() {
      return -1;  // queue()'s, once there is one
    }

    @Implementation
    protected void startWatching(int fd, String[] paths, int mask, int[] wds) {
      int q = queue();
      if (q < 0) return;  // each is -1 already
      for (int i = 0; i < paths.length; i++) {
        byte[] path = paths[i].getBytes(StandardCharsets.UTF_8);
        wds[i] = nativeAdd(q, Arrays.copyOf(path, path.length + 1), mask);
      }
    }

    @Implementation
    protected void stopWatching(int fd, int[] wds) {
      int q = queue;
      if (q < 0) return;
      for (int wd : wds) if (wd >= 0) nativeRemove(q, wd);
    }

    @Implementation
    protected void observe(int fd) {
      try {
        int q = awaitQueue();
        Method onEvent = self.getClass().getMethod("onEvent", int.class, int.class, String.class);
        onEvent.setAccessible(true);
        byte[] events = new byte[8192];
        for (int n; (n = nativeRead(q, events)) > 0;) {
          // struct inotify_event: wd, mask, cookie, len and a name of len bytes, with zeros at its end.
          for (ByteBuffer b = ByteBuffer.wrap(events, 0, n).order(ByteOrder.nativeOrder()); b.remaining() >= 16;) {
            int wd = b.getInt(), mask = b.getInt();
            b.getInt();
            int len = b.getInt(), at = b.position(), end = at;
            while (end < at + len && events[end] != 0) end++;
            b.position(at + len);
            onEvent.invoke(self, wd, mask, len == 0 ? null : new String(events, at, end - at, StandardCharsets.UTF_8));
          }
        }
      } catch (InterruptedException e) {
        // as a device's, whose read is not interrupted either way: the thread is nobody's to interrupt
      } catch (InvocationTargetException e) {
        throw new IllegalStateException(e.getCause());  // the framework's onEvent catches what an app's throws
      } catch (ReflectiveOperationException e) {
        throw new IllegalStateException(e);
      }
    }
  }
}
