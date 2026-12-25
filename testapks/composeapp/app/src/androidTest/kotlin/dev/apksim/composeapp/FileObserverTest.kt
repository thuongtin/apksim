package dev.apksim.composeapp

import android.os.FileObserver
import android.system.OsConstants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith

/** android.os.FileObserver: inotify's events, with the names and the masks an app gets from a device's kernel. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class FileObserverTest {
  @get:Rule val timeout: Timeout = Timeout.seconds(60)

  private val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "observed-${System.nanoTime()}")
  private val observers = mutableListOf<Watch>()

  private inner class Watch(files: List<File>, mask: Int, val fails: Boolean = false) : FileObserver(files, mask) {
    val events = LinkedBlockingQueue<String>()

    override fun onEvent(event: Int, path: String?) {
      events.add("${name(event)} $path")
      if (fails) throw IllegalStateException("what an app's onEvent throws is logged")
    }

    fun next(): String? = events.poll(10, TimeUnit.SECONDS)
  }

  private fun name(event: Int) = when (event and FileObserver.ALL_EVENTS) {
    FileObserver.CREATE -> "CREATE"
    FileObserver.MODIFY -> "MODIFY"
    FileObserver.CLOSE_WRITE -> "CLOSE_WRITE"
    FileObserver.MOVED_FROM -> "MOVED_FROM"
    FileObserver.MOVED_TO -> "MOVED_TO"
    FileObserver.DELETE -> "DELETE"
    else -> "0x${event.toString(16)}"
  }

  private fun watch(mask: Int, vararg files: File = arrayOf(dir), fails: Boolean = false) =
    Watch(files.toList(), mask, fails).also {
      observers += it
      it.startWatching()
    }

  @Before fun folder() = assertTrue(dir.mkdirs())

  @After fun clean() {
    observers.forEach { it.stopWatching() }
    dir.deleteRecursively()
  }

  @Test fun aFoldersFilesAreToldOf() {
    val w = watch(FileObserver.CREATE or FileObserver.CLOSE_WRITE or FileObserver.MOVED_FROM or FileObserver.MOVED_TO or FileObserver.DELETE)
    File(dir, "tệp 😀").writeText("one")
    assertEquals("CREATE tệp 😀", w.next())
    assertEquals("CLOSE_WRITE tệp 😀", w.next())
    assertTrue(File(dir, "tệp 😀").renameTo(File(dir, "b")))
    assertEquals("MOVED_FROM tệp 😀", w.next())
    assertEquals("MOVED_TO b", w.next())
    assertTrue(File(dir, "b").delete())
    assertEquals("DELETE b", w.next())
  }

  // How androidx.datastore's processes hear of each other's writes: a file written aside and renamed over the last one.
  @Test fun aRenameOverAFileIsToldOnItsOwn() {
    val settings = File(dir, "settings").apply { writeText("old") }
    val w = watch(FileObserver.MOVED_TO)
    val aside = File(dir, "settings.tmp").apply { writeText("new") }
    assertTrue(aside.renameTo(settings))
    assertEquals("MOVED_TO settings", w.next())
    assertNull(w.events.poll(200, TimeUnit.MILLISECONDS))
  }

  @Test fun aFinishedFileIsToldOnItsOwn() {
    val w = watch(FileObserver.CLOSE_WRITE)
    File(dir, "picture").outputStream().use {
      it.write(1)
      it.flush()
      assertNull(w.events.poll(200, TimeUnit.MILLISECONDS))
    }
    assertEquals("CLOSE_WRITE picture", w.next())
  }

  @Test fun aWatchedFileHasNoName() {
    val file = File(dir, "log").apply { writeText("one") }
    val w = watch(FileObserver.MODIFY, file)
    file.appendText("two")
    assertEquals("MODIFY null", w.next())
  }

  // inotify_add_watch fails, and nobody says so.
  @Test fun whatIsNotThereIsNotWatched() {
    val late = File(dir, "late")
    val w = watch(FileObserver.ALL_EVENTS, late)
    late.mkdirs()
    File(late, "a").writeText("one")
    assertNull(w.events.poll(200, TimeUnit.MILLISECONDS))
    w.stopWatching()
    w.startWatching()
    File(late, "a").delete()
    assertEquals("DELETE a", generateSequence { w.next() }.first { it.startsWith("DELETE") })
  }

  @Test fun severalFoldersAndTheEndOfAWatch() {
    val folders = listOf("one", "two").map { File(dir, it).apply { mkdirs() } }
    val w = watch(FileObserver.CREATE, *folders.toTypedArray())
    val other = watch(FileObserver.CREATE, folders[1])
    File(folders[0], "a").createNewFile()
    assertEquals("CREATE a", w.next())
    File(folders[1], "b").createNewFile()
    // One watch a folder and process: the last observer to ask has it.
    assertEquals("CREATE b", other.next())
    w.stopWatching()
    File(folders[0], "c").createNewFile()
    // The kernel's word that the watch has ended (IN_IGNORED) may come still: the framework ends it before it forgets its observer.
    assertNull(generateSequence { w.events.poll(200, TimeUnit.MILLISECONDS) }.find { it != "0x8000 null" })
  }

  // More files than the Mac's inotify keeps a descriptor each for.
  @Test fun aLargeFoldersFilesAreAllToldOf() {
    val files = List(5000) { File(dir, "f$it").apply { writeText("one") } }
    val w = watch(FileObserver.MODIFY or FileObserver.CLOSE_WRITE)
    val written = files.filterIndexed { i, _ -> i % 100 == 0 }.onEach { it.appendText("two") }
    val missing = written.flatMap { listOf("MODIFY ${it.name}", "CLOSE_WRITE ${it.name}") }.toMutableSet()
    while (missing.isNotEmpty()) missing -= w.next() ?: break
    assertEquals(emptySet<String>(), missing)
  }

  // A read that a signal ends (EINTR) is not the end of the thread all observers are called on. apksim runs no handler of
  // an app's, so there it is the signal the JVM wakes its own threads with: SIGIO on a Mac.
  @Test fun aSignalEndsNothing() {
    val host = System.getProperties()
    val apksim = host.stringPropertyNames().any { it.startsWith("apksim.") }
    assumeTrue("the JVM's signal on Linux is none of Android's", !apksim || host.getProperty("os.name").orEmpty().startsWith("Mac"))
    val threads = LinkedBlockingQueue<Long>()
    val w = object : FileObserver(dir, CREATE) {
      override fun onEvent(event: Int, path: String?) {
        if (event == CREATE) threads.add(InotifyFixture.thread())
      }
    }
    w.startWatching()
    try {
      File(dir, "a").createNewFile()
      val thread = threads.poll(10, TimeUnit.SECONDS)!!
      assertTrue(InotifyFixture.interrupt(thread, if (apksim) OsConstants.SIGIO else OsConstants.SIGALRM, apksim) > 0)
      File(dir, "b").createNewFile()
      assertEquals(thread, threads.poll(10, TimeUnit.SECONDS))
    } finally {
      w.stopWatching()
    }
  }

  @Test fun anExceptionInOnEventEndsNothing() {
    val w = watch(FileObserver.CREATE, fails = true)
    File(dir, "a").createNewFile()
    assertEquals("CREATE a", w.next())
    File(dir, "b").createNewFile()
    assertEquals("CREATE b", w.next())
  }

  @Test fun missingParentDoesNotPreventAnotherWatch() {
    val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
    val dir = File(cache, "watch-" + System.nanoTime())
    assertTrue(dir.mkdir())
    val seen = CountDownLatch(1)
    val observer = object : FileObserver(listOf(File(dir, "missing/child"), dir), FileObserver.CREATE) {
      override fun onEvent(event: Int, path: String?) {
        if (path == "created") seen.countDown()
      }
    }
    try {
      observer.startWatching()
      File(dir, "created").writeText("created")
      assertTrue(seen.await(10, TimeUnit.SECONDS))
    } finally {
      observer.stopWatching()
      dir.deleteRecursively()
    }
  }

  // inotify has no watch for a path that does not exist, so it is the folder itself that a later start watches.
  @Test fun aLaterStartRetriesAMissingFolder() {
    val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
    val parent = File(cache, "missing-" + System.nanoTime())
    val seen = CountDownLatch(1)
    val observer = object : FileObserver(parent, FileObserver.CREATE) {
      override fun onEvent(event: Int, path: String?) {
        if (event and FileObserver.CREATE != 0) seen.countDown()
      }
    }
    try {
      observer.startWatching()
      observer.stopWatching()
      assertTrue(parent.mkdir())
      observer.startWatching()
      File(parent, "created").writeText("created")
      assertTrue(seen.await(10, TimeUnit.SECONDS))
    } finally {
      observer.stopWatching()
      parent.deleteRecursively()
    }
  }
}
