package dev.apksim.composeapp

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.net.URI
import java.net.URL
import java.util.zip.ZipFile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The APKs' files as Java resources: the app's loader has the test APK and the app on its path and nothing of the
 * platform's, and gives each file the URL of its place in the APK. Code that has no Context yet cuts the APK's path out
 * of the one for AndroidManifest.xml.
 */
@RunWith(AndroidJUnit4::class)
class AppResourcesTest {
  private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationInfo.sourceDir

  private fun url(apk: String, name: String) = "jar:" + File(apk).toURI() + "!/" + name
  private fun entry(apk: String, name: String) = ZipFile(apk).use { zip -> zip.getInputStream(zip.getEntry(name)).use { it.readBytes() } }
  private fun URL.bytes() = openStream().use { it.readBytes() }

  @Test
  fun aFileOnlyTheAppHasIsNamedByItsPlaceInTheApk() {
    val expected = url(app, APP_ONLY)
    val bytes = entry(app, APP_ONLY)
    val loader = ComposeApp::class.java.classLoader!!
    val context = InstrumentationRegistry.getInstrumentation().targetContext.classLoader
    // By reflection the JVM's own here, which was `loader` before the app's classes said the Context's; the same on a device.
    val told = Class::class.java.getMethod("getClassLoader").invoke(ComposeApp::class.java) as ClassLoader
    for ((what, found) in mapOf(
      "Class" to ComposeApp::class.java.getResource("/$APP_ONLY"),
      "Class of an array" to Array<ComposeApp>::class.java.getResource("/$APP_ONLY"),
      "ClassLoader" to loader.getResource(APP_ONLY),
      "the Context's" to context.getResource(APP_ONLY),
      "the one native code is told of" to told.getResource(APP_ONLY),
      "getResources" to loader.getResources(APP_ONLY).toList().single(),
    )) {
      assertEquals(what, expected, found?.toString())
      assertArrayEquals(what, bytes, found!!.bytes())
    }
    assertArrayEquals(bytes, ComposeApp::class.java.getResourceAsStream("/$APP_ONLY")!!.use { it.readBytes() })
    assertArrayEquals(bytes, loader.getResourceAsStream(APP_ONLY)!!.use { it.readBytes() })
    assertArrayEquals(bytes, context.getResourceAsStream(APP_ONLY)!!.use { it.readBytes() })
  }

  @Test
  fun theManifestIsTheApksAndNotTheFrameworks() {
    val loader = ComposeApp::class.java.classLoader!!
    val all = loader.getResources(MANIFEST).toList()
    // The test APK is before the app it tests on the path.
    val test = File(URI(all[0].path.substringBefore("!/"))).path
    assertNotNull(test, ZipFile(test).use { it.getEntry("assets/test_fixture.json") })
    assertEquals(listOf(url(test, MANIFEST), url(app, MANIFEST)), all.take(2).map { it.toString() })
    assertEquals(url(test, MANIFEST), ComposeApp::class.java.getResource("/$MANIFEST")?.toString())
    assertEquals(url(test, MANIFEST), loader.getResource(MANIFEST)?.toString())
    assertArrayEquals(entry(test, MANIFEST), ComposeApp::class.java.getResourceAsStream("/$MANIFEST")!!.use { it.readBytes() })
  }

  @Test
  fun aNameIsReadBesideItsClassAsBefore() {
    assertNull(ComposeApp::class.java.getResource(MANIFEST))
    assertNull(ComposeApp::class.java.getResourceAsStream(MANIFEST))
    assertEquals("$DIR/beside.txt", AppResourcesTest::class.java.getResource("beside.txt")?.path?.substringAfter("!/"))
    assertEquals("beside", AppResourcesTest::class.java.getResourceAsStream("beside.txt")!!.reader().readText().trim())
  }

  private companion object {
    const val MANIFEST = "AndroidManifest.xml"
    const val APP_ONLY = "META-INF/com/android/build/gradle/app-metadata.properties"
    const val DIR = "dev/apksim/composeapp"
  }
}
