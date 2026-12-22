package dev.apksim.composeapp

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.View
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
 * ?work=MS: each run takes that long and redraws a view, whose every drawing must come in a frame (after its doFrame), so
 * the end also says how many did not.
 */
class SelfPostActivity : Activity() {
  private val handler = Handler(Looper.getMainLooper())
  private lateinit var shown: TextView
  private var taps = 0
  private var frames = 0
  private var inFrame = false
  private var strayDraws = 0
  private lateinit var wheel: View

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    shown = TextView(this).apply { textSize = 18f; text = "self-post: not started" }
    setContentView(LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(32, 200, 32, 32)
      addView(shown)
      addView(Button(context).apply { text = "Start"; setOnClickListener { spin() } })
      addView(Button(context).apply { text = "Count"; setOnClickListener { taps++ } })
      wheel = Wheel(context)
      addView(wheel, 200, 200)
    })
    if (intent?.data?.getQueryParameter("at") == "create") spin()
  }

  private fun spin() {
    taps = 0
    frames = 0
    strayDraws = 0
    val work = intent?.data?.getQueryParameter("work")?.toLong() ?: 0
    shown.text = "self-post: running"
    val started = SystemClock.uptimeMillis()
    val scroller = Scroller(this).apply { startScroll(0, 0, 0, 1000, SPIN_MS) }
    var running = true
    Choreographer.getInstance().postFrameCallback(object : Choreographer.FrameCallback {
      override fun doFrame(frameTimeNanos: Long) {
        frames++
        inFrame = true
        shown.invalidate()  // so that `fps` counts these too
        if (running) Choreographer.getInstance().postFrameCallback(this)
      }
    })
    // The view's traversal holds the queue's other messages back until its frame, but not asynchronous ones, which are
    // what a coroutine on Dispatchers.Main posts.
    val handler = if (work > 0) Handler.createAsync(mainLooper) else handler
    handler.post(object : Runnable {
      override fun run() {
        if (scroller.computeScrollOffset()) {
          if (work > 0) {
            inFrame = false
            val until = System.nanoTime() + work * 1_000_000
            while (System.nanoTime() < until) Unit
            wheel.invalidate()
          }
          handler.postDelayed(this, 0)
          return
        }
        running = false
        val took = SystemClock.uptimeMillis() - started
        shown.text = "self-post: ended " + (if (took < SPIN_MS + 500) "on time" else "after $took ms") +
          ", " + (if (frames >= 20) "frames" else "$frames frames") + ", taps $taps" +
          (if (work > 0) ", stray draws $strayDraws" else "")
      }
    })
  }

  private inner class Wheel(context: Context) : View(context) {
    override fun onDraw(canvas: Canvas) {
      if (!inFrame) strayDraws++
    }
  }

  private companion object {
    const val SPIN_MS = 1500
  }
}
