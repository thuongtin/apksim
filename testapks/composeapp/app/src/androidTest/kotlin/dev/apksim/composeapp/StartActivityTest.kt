package dev.apksim.composeapp

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.ComponentName
import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.util.TypedValue
import android.view.WindowManager
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.UiDevice
import java.util.Collections
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * With `-e startActivities true` (apksim's --start-activities): an activity the app starts comes up, as on a device,
 * and the one that started it is stopped behind it.
 */
@RunWith(AndroidJUnit4::class)
class StartActivityTest {
  @Test
  fun anActivityTheAppStartsComesUp() {
    assumeTrue(InstrumentationRegistry.getArguments().getString("startActivities") == "true")
    SecondActivity.createdWith = null
    SecondActivity.resumed = false
    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
      scenario.onActivity { it.startActivity(Intent(it, SecondActivity::class.java).putExtra("from", "main")) }
      InstrumentationRegistry.getInstrumentation().waitForIdleSync()
      assertEquals("main", SecondActivity.createdWith)
      assertTrue(SecondActivity.resumed)
      assertEquals(Lifecycle.State.CREATED, scenario.state)
    }
  }

  /** NEW_TASK | CLEAR_TASK (an app restarting itself): a new instance comes up and the old one is destroyed. */
  @Test
  fun aClearTaskStartRecreatesTheActivity() {
    assumeTrue(InstrumentationRegistry.getArguments().getString("startActivities") == "true")
    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
      lateinit var first: MainActivity
      scenario.onActivity {
        first = it
        it.startActivity(Intent(it, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
      }
      InstrumentationRegistry.getInstrumentation().waitForIdleSync()
      assertTrue("the first instance is destroyed", first.isDestroyed)
      // The lifecycle monitor answers on the main thread only; a device runs this body on the instrumentation's.
      var resumed: Collection<android.app.Activity> = emptyList()
      InstrumentationRegistry.getInstrumentation().runOnMainSync {
        resumed = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
          .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).toList()
      }
      assertTrue("a new MainActivity is resumed: $resumed", resumed.any { it is MainActivity && it !== first })
    }
  }

  /**
   * A component no class of the app is named after: the app's AppComponentFactory is asked for it by name, and what it
   * answers is that component's activity, of whatever class. After recreate() the factory is asked for the same name, not
   * for the class of the instance that goes: an app that shows a splash until its dex files are unpacked (large ones do,
   * at the first launch) gets from it to its real activity this way.
   */
  @Test
  fun theAppsFactoryMakesAnActivityWhoseClassIsNotInTheApk() {
    assumeTrue(InstrumentationRegistry.getArguments().getString("startActivities") == "true")
    StandInActivity.unpacked = false
    StandInActivity.asked.clear()
    val component = ComponentName(InstrumentationRegistry.getInstrumentation().targetContext, StandInActivity.COMPONENT)
    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
      try {
        scenario.onActivity { it.startActivity(Intent().setComponent(component)) }
        val splash = resumed()
        assertEquals(StandInActivity::class.java, splash.javaClass)
        assertDescribedAs(component, splash)

        StandInActivity.unpacked = true
        InstrumentationRegistry.getInstrumentation().runOnMainSync { splash.recreate() }
        val real = resumed()
        assertEquals(StandInActivity.Replaced::class.java, real.javaClass)
        assertEquals("splash", (real as StandInActivity.Replaced).restoredFrom)
        assertDescribedAs(component, real)
        assertEquals(List(2) { StandInActivity.COMPONENT }, StandInActivity.asked.toList())

        // It is found running under its component's name too: a singleTop one takes the start itself.
        InstrumentationRegistry.getInstrumentation().runOnMainSync { real.startActivity(Intent().setComponent(component)) }
        assertSame(real, resumed())
        assertEquals(1, real.newIntents)
      } finally {
        InstrumentationRegistry.getInstrumentation().runOnMainSync { resumedNow().forEach { it.finish() } }
      }
    }
  }

  /** A class the factory itself misses is the one the failed start names, not the activity it was asked for. */
  @Test
  fun aClassTheAppsFactoryMissesIsTheOneNamed() {
    assumeTrue(InstrumentationRegistry.getArguments().getString("startActivities") == "true")
    // Here the start throws once the main thread gets to it; on a device the app's process ends.
    assumeTrue(System.getProperties().stringPropertyNames().any { it.startsWith("apksim.") })
    val component = ComponentName(InstrumentationRegistry.getInstrumentation().targetContext, StandInActivity.COMPONENT)
    StandInActivity.needs = "dev.apksim.composeapp.NotThereEither"
    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
      try {
        val thrown = runCatching {
          scenario.onActivity { it.startActivity(Intent().setComponent(component)) }
          InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        }.exceptionOrNull()
        val causes = generateSequence(thrown) { it.cause }.toList()
        assertTrue("$causes", causes.any { it is ClassNotFoundException && "NotThereEither" in it.message.orEmpty() })
      } finally {
        StandInActivity.needs = null
      }
    }
  }

  /** What the manifest says of [component] is what [activity] has. */
  private fun assertDescribedAs(component: ComponentName, activity: Activity) {
    assertEquals(component, activity.componentName)
    assertEquals("Stand-in", activity.title.toString())
    assertEquals(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING,
      activity.window.attributes.softInputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST)
    val light = TypedValue()
    assertTrue(activity.theme.resolveAttribute(android.R.attr.isLightTheme, light, true))
    assertEquals("the component's own theme, which is dark", 0, light.data)
  }

  private fun resumed(): Activity {
    InstrumentationRegistry.getInstrumentation().waitForIdleSync()
    var now: List<Activity> = emptyList()
    InstrumentationRegistry.getInstrumentation().runOnMainSync { now = resumedNow() }
    return now.single()
  }

  private fun resumedNow(): List<Activity> =
    ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).toList()

  /** finish() in onCreate: onDestroy is next, with no onStart, onResume, onPause or onStop, and the one below resumes. */
  @Test
  fun anActivityFinishedInOnCreateIsNotStarted() {
    assumeTrue(InstrumentationRegistry.getArguments().getString("startActivities") == "true")
    assertEquals(listOf("created", "destroyed"), eventsOfOneThatFinishesWhen("created"))
  }

  /** finish() in onStart: no onResume and so no onPause, but onStop. */
  @Test
  fun anActivityFinishedInOnStartIsNotResumed() {
    assumeTrue(InstrumentationRegistry.getArguments().getString("startActivities") == "true")
    assertEquals(listOf("created", "started", "stopped", "destroyed"), eventsOfOneThatFinishesWhen("started"))
  }

  /** The same for the new instance of a relaunch, which recreate() makes. */
  @Test
  fun aRecreatedActivityFinishedInOnCreateIsNotStarted() {
    val events = Collections.synchronizedList(mutableListOf<String>())
    ActivityScenario.launch(SecondActivity::class.java).use { scenario ->
      lateinit var first: Activity
      scenario.onActivity { first = it }
      recording({ if (it is SecondActivity) (if (it === first) "old" else "new") else null }, { event, a ->
        events += event
        if (event == "new created") a.finish()
      }) {
        scenario.onActivity { it.recreate() }
        awaitEvent(events, "new destroyed")
      }
    }
    assertEquals(listOf("old paused", "old stopped", "old destroyed", "new created", "new destroyed"), events)
  }

  /** The same for the new instance a rotation makes: the activity handles no configuration change itself. */
  @Test
  fun anActivityRecreatedForARotationAndFinishedInOnCreateIsNotStarted() {
    assertEquals(listOf("new created", "new destroyed"), eventsAfterARotationOfOneThatFinishesWhen("new created"))
  }

  /** And one that finishes in onStart is stopped, but not resumed and so not paused. */
  @Test
  fun anActivityRecreatedForARotationAndFinishedInOnStartIsNotResumed() {
    assertEquals(
      listOf("new created", "new started", "new stopped", "new destroyed"),
      eventsAfterARotationOfOneThatFinishesWhen("new started"),
    )
  }

  /** Launched by the test itself: such an activity has no window, so there is none to give the focus to. */
  @Test
  fun aLaunchedActivityFinishedInOnStartIsDestroyed() {
    assertEquals(listOf("created", "started", "stopped", "destroyed"), eventsOfALaunchedOneThatFinishesWhen("started"))
  }

  @Test
  fun aLaunchedActivityFinishedInOnResumeIsDestroyed() {
    assertEquals(
      listOf("created", "started", "resumed", "paused", "stopped", "destroyed"),
      eventsOfALaunchedOneThatFinishesWhen("resumed"),
    )
  }

  private fun eventsOfALaunchedOneThatFinishesWhen(finishAt: String): List<String> {
    val events = Collections.synchronizedList(mutableListOf<String>())
    recording({ if (it is SecondActivity) "" else null }, { event, a ->
      events += event
      if (event == finishAt) a.finish()
    }) {
      ActivityScenario.launch(SecondActivity::class.java).use { scenario ->
        awaitEvent(events, "destroyed")
        assertEquals(Lifecycle.State.DESTROYED, scenario.state)
      }
    }
    return events
  }

  private fun eventsAfterARotationOfOneThatFinishesWhen(finishAt: String): List<String> {
    val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    val events = Collections.synchronizedList(mutableListOf<String>())
    ActivityScenario.launch(SecondActivity::class.java).use { scenario ->
      lateinit var first: Activity
      scenario.onActivity { first = it }
      recording({ if (it is SecondActivity && it !== first) "new" else null }, { event, a ->
        events += event
        if (event == finishAt) a.finish()
      }) {
        try {
          device.setOrientationLeft()
          awaitEvent(events, "new destroyed")
        } finally {
          device.setOrientationNatural()
          device.unfreezeRotation()
        }
      }
    }
    return events
  }

  private fun eventsOfOneThatFinishesWhen(finishAt: String): List<String> {
    val events = Collections.synchronizedList(mutableListOf<String>())
    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
      recording({ if (it is SecondActivity) "" else null }, { event, a ->
        events += event
        if (event == finishAt) a.finish()
      }) {
        scenario.onActivity { it.startActivity(Intent(it, SecondActivity::class.java)) }
        awaitEvent(events, "destroyed")
      }
      assertEquals(Lifecycle.State.RESUMED, scenario.state)
    }
    return events
  }

  private fun awaitEvent(events: List<String>, event: String) {
    val end = SystemClock.uptimeMillis() + 8_000
    while (event !in events && SystemClock.uptimeMillis() < end) SystemClock.sleep(20)
    InstrumentationRegistry.getInstrumentation().waitForIdleSync()
  }

  /** Runs [block] while [on] gets each lifecycle event of the activities [name] names, as "name event". */
  private fun recording(name: (Activity) -> String?, on: (String, Activity) -> Unit, block: () -> Unit) {
    val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
    val callbacks = object : Application.ActivityLifecycleCallbacks {
      private fun event(a: Activity, what: String) { name(a)?.let { on("$it $what".trim(), a) } }
      override fun onActivityCreated(a: Activity, s: Bundle?) = event(a, "created")
      override fun onActivityStarted(a: Activity) = event(a, "started")
      override fun onActivityResumed(a: Activity) = event(a, "resumed")
      override fun onActivityPaused(a: Activity) = event(a, "paused")
      override fun onActivityStopped(a: Activity) = event(a, "stopped")
      override fun onActivitySaveInstanceState(a: Activity, s: Bundle) {}
      override fun onActivityDestroyed(a: Activity) = event(a, "destroyed")
    }
    app.registerActivityLifecycleCallbacks(callbacks)
    try {
      block()
    } finally {
      app.unregisterActivityLifecycleCallbacks(callbacks)
    }
  }

  /** The task ids of the SecondActivity that comes up next and of the activity [start] is run on (the one launched). */
  private fun taskIdsAcross(start: (Activity) -> Unit): Pair<Int, Int> {
    assumeTrue(InstrumentationRegistry.getArguments().getString("startActivities") == "true")
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    var before = -1
    SecondActivity.resumed = false
    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
      scenario.onActivity {
        before = it.taskId
        start(it)
      }
      instrumentation.waitForIdleSync()
      for (i in 1..50) if (!SecondActivity.resumed || scenario.state != Lifecycle.State.DESTROYED) Thread.sleep(100)
      assertTrue(SecondActivity.resumed)
      assertEquals("the first activity is gone", Lifecycle.State.DESTROYED, scenario.state)
    }
    var after = -1
    instrumentation.runOnMainSync {
      val second = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single()
      after = second.taskId
      val tasks = second.getSystemService(ActivityManager::class.java).appTasks.map { it.taskInfo!!.taskId }
      assertTrue("$after in $tasks", after in tasks)
      second.finish()
    }
    instrumentation.waitForIdleSync()
    return before to after
  }

  private fun second(from: Activity) = Intent(from, SecondActivity::class.java)

  /** A splash screen's hand-off: the next activity starts in the task of the one that finishes behind it. */
  @Test
  fun aHandOffStaysInTheTask() {
    val (before, after) = taskIdsAcross {
      it.startActivity(second(it))
      it.finish()
    }
    assertEquals(before, after)
  }

  /** The other order: the finishing activity is still there, and starts the next one in its own task. */
  @Test
  fun aFinishingActivityStartsTheNextInItsTask() {
    val (before, after) = taskIdsAcross {
      it.finish()
      it.startActivity(second(it))
    }
    assertEquals(before, after)
  }

  /** With NEW_TASK a task whose every activity is finishing is not one to reuse. */
  @Test
  fun aNewTaskStartFromTheLastFinishingActivityIsANewTask() {
    val (before, after) = taskIdsAcross {
      it.finish()
      it.startActivity(second(it).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
    assertNotEquals(before, after)
  }

  /** The same without NEW_TASK, from an activity whose task was removed (apksim's answer; not compared with a device). */
  @Test
  fun aRemovedActivityDoesNotPassItsTaskOn() {
    val (before, after) = taskIdsAcross {
      it.finishAndRemoveTask()
      it.startActivity(second(it))
    }
    assertNotEquals(before, after)
  }

  /** A removed task is not reused either. */
  @Test
  fun aStartAfterTheTaskWasRemovedIsANewTask() {
    val (before, after) = taskIdsAcross {
      it.finishAndRemoveTask()
      it.startActivity(second(it).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
    assertNotEquals(before, after)
  }

  /** What the one who sends a PendingIntent fills in reaches the activity, as a tap on a widget's list row does. */
  @Test
  fun anIntentSendersFillInIntentReachesTheActivity() {
    assumeTrue(InstrumentationRegistry.getArguments().getString("startActivities") == "true")
    SecondActivity.createdWith = null
    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
      scenario.onActivity {
        val sender = PendingIntent.getActivity(it, 7, Intent(it, SecondActivity::class.java), PendingIntent.FLAG_MUTABLE).intentSender
        it.startIntentSender(sender, Intent().putExtra("from", "the row"), 0, 0, 0)
      }
      InstrumentationRegistry.getInstrumentation().waitForIdleSync()
      assertEquals("the row", SecondActivity.createdWith)
    }
  }
}
