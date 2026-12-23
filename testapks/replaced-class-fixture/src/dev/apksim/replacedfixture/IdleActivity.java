package dev.apksim.replacedfixture;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.MessageQueue;

/** Idle handlers that throw: each is called once, the one after them each time the queue is idle, and the app goes on. */
public class IdleActivity extends Activity {
  private int exceptions;
  private int errors;
  private int after;

  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    MessageQueue queue = Looper.myQueue();
    queue.addIdleHandler(() -> {
      exceptions++;
      throw new IllegalStateException("from an idle handler");
    });
    queue.addIdleHandler(() -> {
      errors++;
      throw new NoSuchMethodError("from an idle handler");
    });
    queue.addIdleHandler(() -> {
      after++;
      return true;
    });
    Handler main = new Handler();
    for (int i = 1; i <= 3; i++) main.postDelayed(() -> { }, 100 * i);
    main.postDelayed(() -> {
      Say.line("one that throws an exception ran " + exceptions + ", an error " + errors + ", the next one again " + (after > 1));
      finishAndRemoveTask();
    }, 500);
  }
}
