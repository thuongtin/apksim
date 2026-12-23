package org.robolectric.shadows;

import android.os.Looper;
import android.os.Message;
import android.os.MessageQueue;
import android.os.SystemClock;
import android.util.Log;
import android.view.Choreographer;
import java.lang.reflect.Field;
import java.time.Duration;
import java.util.List;
import org.robolectric.shadow.api.Shadow;

/**
 * {@link ShadowPausedLooper#idle} and {@link ShadowPausedLooper#idleFor} for a running instance: they run the main
 * queue's due messages in the same order, but not for ever.
 *
 * <p>In a running instance only Host's loop moves the clock, between two of these calls, so a task that posts itself again
 * with no delay until some time has passed (a wheel picker polling its Scroller) is always due and its Scroller never
 * ends: the call did not return and the app hung. On a device the clock goes on, and frames and input get their turn
 * between two messages. So once {@code nanos} of real time have passed, a message posted at the time the clock still
 * shows is left for the next call: with a clock that had gone on, it would be due then. A message that was due earlier is
 * never left, and none is while the Choreographer's frame waits behind it: Host draws the frame of a vsync the clock has
 * passed.
 */
public final class ApksimLooper {
  /** How long a turn of Host's loop runs messages before it leaves one: two frames at 120 Hz. */
  public static final long TURN_NANOS = 16_000_000L;

  /** The same while an activity starts and until the first frame, whose chains of messages run long: a frame waits. */
  public static final long STARTING_NANOS = 100_000_000L;

  private ApksimLooper() {}

  /**
   * Moves the clock on by {@code ms} (0: not at all), running what comes due at its own time. On the main thread.
   * Messages are left once {@code nanos} have passed; the clock moves by all of {@code ms} anyway, and what is due by then
   * gets a quarter of {@code nanos} more, so that each turn draws its frame.
   */
  public static void idleFor(long ms, long nanos) {
    Looper main = Looper.getMainLooper();
    ShadowPausedLooper shadow = Shadow.extract(main);
    long start = System.nanoTime();
    long end = SystemClock.uptimeMillis() + ms;
    if (ms > 0) {
      for (long next = shadow.getNextScheduledTaskTime().toMillis(); next != 0 && next <= end;
          next = shadow.getNextScheduledTaskTime().toMillis()) {
        advanceTo(next);
        if (!drain(main, start, nanos)) {
          // A vsync due by the end is behind what is left now, and ahead of what that posts once the clock is there.
          start = System.nanoTime();
          nanos /= 4;
          break;
        }
      }
      advanceTo(end);
    }
    drain(main, start, nanos);
  }

  /** What ActivityController runs between an activity's steps: in a test run Robolectric's idle, as before. */
  public static void idleStarting(ShadowLooper main) {
    if (System.getProperty("apksim.instrument") != null) main.idleIfPaused();
    else idleFor(0, STARTING_NANOS);
  }

  private static void advanceTo(long uptimeMs) {
    ShadowSystemClock.advanceBy(Duration.ofMillis(uptimeMs - SystemClock.uptimeMillis()));
  }

  /** ShadowPausedLooper's IdlingRunnable, until nothing is due (true) or a message is left (false). */
  private static boolean drain(Looper main, long start, long nanos) {
    MessageQueue queue = main.getQueue();
    while (true) {
      Message msg;
      try (TestLooperManagerCompat manager = TestLooperManagerCompat.acquire(main)) {
        Long when = manager.peekWhen();
        long now = SystemClock.uptimeMillis();
        if (when == null || when > now) return true;
        if (when == now && System.nanoTime() - start >= nanos && !frameWaits()) return false;
        msg = manager.poll();
      }
      if (msg == null) return true;
      msg.getTarget().dispatchMessage(msg);
      ShadowPausedLooper.shadowMsg(msg).recycleUnchecked();
      runIdleHandlers(queue);
    }
  }

  private static Field receiver, pending;

  /**
   * Whether the message with the main Choreographer's frame is in the queue: its vsync has come, and doFrame has not run.
   * What is ahead of it is what was posted before it, so this ends.
   */
  private static boolean frameWaits() {
    Choreographer main = Choreographer.getMainThreadInstance();
    if (main == null) return false;
    try {
      if (pending == null) {
        receiver = Choreographer.class.getDeclaredField("mDisplayEventReceiver");
        receiver.setAccessible(true);
        Field f = receiver.getType().getDeclaredField("mHavePendingVsync");
        f.setAccessible(true);
        pending = f;
      }
      return pending.getBoolean(receiver.get(main));
    } catch (ReflectiveOperationException e) {
      throw new AssertionError(e);
    }
  }

  private static void runIdleHandlers(MessageQueue queue) {
    List<MessageQueue.IdleHandler> handlers;
    synchronized (queue) {
      if (!queue.isIdle()) return;
      ShadowPausedMessageQueue shadow = Shadow.extract(queue);
      handlers = shadow.getIdleHandlersCopy();
    }
    for (MessageQueue.IdleHandler handler : handlers) {
      if (!queueIdle(handler)) queue.removeIdleHandler(handler);
    }
  }

  /**
   * Calls an idle handler and answers whether it stays, as MessageQueue.next does: what it throws is logged and it goes.
   * Robolectric's own loop, which test runs keep, calls this too (scripts/relocate-libs.java patchShadowPausedLooper).
   */
  public static boolean queueIdle(MessageQueue.IdleHandler handler) {
    try {
      return handler.queueIdle();
    } catch (Throwable t) {
      Log.wtf("MessageQueue", "IdleHandler threw exception", t);
      return false;
    }
  }
}
