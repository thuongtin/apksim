package dev.apksim.composeapp

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Scroller
import android.widget.TextView

/**
 * apksim://self-post: a task that posts itself again with no delay until a [Scroller] has ended, as wheel pickers do.
 * The Scroller ends when the clock says so, which on a device goes on while the main thread runs message after message,
 * and taps and frames get their turn between them.
 *
 * "Start" runs it for 1.5 s, "Count" counts taps meanwhile. ?at=create starts it in onCreate, before the first frame.
 */
class SelfPostActivity : Activity() {
  private val handler = Handler(Looper.getMainLooper())
  private lateinit var shown: TextView
  private var taps = 0
  private var frames = 0

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    shown = TextView(this).apply { textSize = 18f; text = "self-post: not started" }
    setContentView(LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(32, 200, 32, 32)
      addView(shown)
      addView(Button(context).apply { text = "Start"; setOnClickListener { spin() } })
      addView(Button(context).apply { text = "Count"; setOnClickListener { taps++ } })
    })
    if (intent?.data?.getQueryParameter("at") == "create") spin()
  }

  private fun spin() {
    taps = 0
    frames = 0
    shown.text = "self-post: running"
    val started = SystemClock.uptimeMillis()
    val scroller = Scroller(this).apply { startScroll(0, 0, 0, 1000, SPIN_MS) }
    var running = true
    Choreographer.getInstance().postFrameCallback(object : Choreographer.FrameCallback {
      override fun doFrame(frameTimeNanos: Long) {
        frames++
        shown.invalidate()  // so that `fps` counts these too
        if (running) Choreographer.getInstance().postFrameCallback(this)
      }
    })
    handler.post(object : Runnable {
      override fun run() {
        if (scroller.computeScrollOffset()) {
          handler.postDelayed(this, 0)
          return
        }
        running = false
        val took = SystemClock.uptimeMillis() - started
        shown.text = "self-post: ended " + (if (took < SPIN_MS + 500) "on time" else "after $took ms") +
          ", " + (if (frames >= 20) "frames" else "$frames frames") + ", taps $taps"
      }
    })
  }

  private companion object {
    const val SPIN_MS = 1500
  }
}
