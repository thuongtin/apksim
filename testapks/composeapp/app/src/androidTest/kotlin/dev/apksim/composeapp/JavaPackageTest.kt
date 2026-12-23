package dev.apksim.composeapp

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dalvik.system.DexClassLoader
import dalvik.system.InMemoryDexClassLoader
import java.com.example.Widget
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import java.io.Serializable
import java.lang.reflect.ParameterizedType
import java.nio.ByteBuffer
import java.util.concurrent.Callable
import java.util.zip.ZipFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * An app's class in a package under `java` that the platform does not have ([Widget]). ART refuses only what its boot
 * class path has, so the class is one like any other, under its own name wherever the app can see it.
 */
@RunWith(AndroidJUnit4::class)
class JavaPackageTest {
  abstract class Told : Serializable {
    protected open fun told(): String = "told"
  }

  private class Kept(val widget: Widget?, val type: Class<*>) : Serializable

  @JvmField val widgets: List<Widget> = listOf(Widget(Widget.Kind.SMALL), Widget(Widget.Kind.LARGE))
  private val name = "java.com.example.Widget"
  private val host: ClassLoader = JavaPackageTest::class.java.classLoader!!

  @Test
  fun itsCodeRuns() {
    val (small, large) = widgets
    assertEquals("widget, told", small.tell())
    assertEquals("LARGE 7", large.later().get())
    assertEquals(Widget.Kind.LARGE, small.next())
    assertTrue(small < large)
  }

  @Test
  fun itHasItsNameAndTheAppsLoader() {
    val c = Widget::class.java
    assertEquals(name, c.name)
    assertEquals("java.com.example", c.`package`!!.name)
    assertEquals("[L$name;", arrayOf(widgets[0]).javaClass.name)
    assertSame(host, c.classLoader)
    assertSame(c, Class.forName(name))
    assertSame(c, Class.forName(name, false, host))
    assertSame(c, host.loadClass(name))
    assertSame(c, Widget.byName(name))
    assertSame("a class of its own package's asks the app's loader", JavaPackageTest::class.java, Widget.byName(JavaPackageTest::class.java.name))
    assertSame(c, InstrumentationRegistry.getInstrumentation().context.classLoader.loadClass(name))
    assertThrows(ClassNotFoundException::class.java) { host.loadClass("java.com.example.Missing") }
    assertThrows(ClassNotFoundException::class.java) { host.loadClass("java.util.Missing") }
  }

  @Test
  fun itFindsTheAppsFiles() {
    assertEquals("the app's own", Widget.text())
    assertEquals(host.getResource("java-package.properties"), Widget::class.java.getResource("/java-package.properties"))
  }

  @Test
  fun reflectionNamesIt() {
    val type = JavaPackageTest::class.java.getField("widgets").genericType as ParameterizedType
    assertSame(Widget::class.java, type.actualTypeArguments[0])
    assertSame(Widget::class.java, (Widget::class.java.genericInterfaces[0] as ParameterizedType).actualTypeArguments[0])
    val mark = Widget::class.java.getMethod("tell").getAnnotation(Widget.Mark::class.java)!!
    assertEquals(Widget::class, mark.type)
    assertEquals(Widget.Kind.LARGE, mark.kind)
    val made = Widget::class.java.getConstructor(Widget.Kind::class.java).newInstance(Widget.Kind.LARGE)
    assertEquals("widget, told", Widget::class.java.getMethod("tell").invoke(made))
    assertEquals(name, Throwable().let { t -> try { Widget.byName("none"); t } catch (e: ClassNotFoundException) { e } }
      .stackTrace.first { it.methodName == "byName" }.className)
  }

  @Test
  fun serializationKeepsItsName() {
    val bytes = ByteArrayOutputStream().also { out -> ObjectOutputStream(out).use { it.writeObject(Kept(null, Widget::class.java)) } }.toByteArray()
    assertTrue(String(bytes, Charsets.ISO_8859_1).contains(name))
    val back = ObjectInputStream(ByteArrayInputStream(bytes)).use { it.readObject() } as Kept
    assertSame(Widget::class.java, back.type)
    val widget = ByteArrayOutputStream().also { out -> ObjectOutputStream(out).use { it.writeObject(widgets[1]) } }.toByteArray()
    assertEquals(Widget.Kind.LARGE, (ObjectInputStream(ByteArrayInputStream(widget)).use { it.readObject() } as Widget).kind)
  }

  @Test
  fun nativeCodeFindsIt() {
    Widget.load()
    assertEquals("widget, told", Widget.exported(widgets[0]))
    val all = widgets.toTypedArray()
    assertSame(all[1], all[0].registered(all))
    assertEquals("SMALL 2", all[0].later().get())
  }

  /** Each loader of code loaded at run time has the class of its own file, as for any other name. */
  @Test
  fun codeLoadedAtRunTimeHasItsOwn() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val apk = File(instrumentation.targetContext.codeCacheDir, "javapackage.apk")
    apk.delete()
    try {
      instrumentation.context.assets.open("plugin.apk").use { from -> apk.outputStream().use { from.copyTo(it) } }
      assertTrue(apk.setReadOnly())
      val dex = ZipFile(apk).use { zip ->
        zip.entries().asSequence().filter { Regex("classes\\d*\\.dex").matches(it.name) }
          .map { e -> ByteBuffer.wrap(zip.getInputStream(e).use { it.readBytes() }) }.toList().toTypedArray()
      }
      val platform = Any::class.java.classLoader
      for (loader in listOf(DexClassLoader(apk.path, null, null, platform), InMemoryDexClassLoader(dex, platform))) {
        val c = loader.loadClass(name)
        assertNotSame(Widget::class.java, c)
        assertEquals(name, c.name)
        assertSame(loader, c.classLoader)
        assertSame(c, loader.loadClass(name))
        assertSame(c, Class.forName(name, true, loader))
        assertSame("its superclass is that loader's", loader, c.superclass!!.classLoader)
        assertEquals("the plugin's LARGE 9", (c.getDeclaredConstructor().newInstance() as Callable<*>).call())
        assertThrows(ClassNotFoundException::class.java) { loader.loadClass("java.com.example.Missing") }
      }
      assertSame("a parent's comes first", Widget::class.java, DexClassLoader(apk.path, null, null, host).loadClass(name))
    } finally {
      apk.setWritable(true)
      apk.delete()
    }
  }
}
