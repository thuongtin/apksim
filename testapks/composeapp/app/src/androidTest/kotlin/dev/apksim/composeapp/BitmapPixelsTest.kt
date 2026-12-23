package dev.apksim.composeapp

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.HardwareRenderer
import android.graphics.PixelFormat
import android.graphics.RenderNode
import android.media.Image
import android.media.ImageReader
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.nio.Buffer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.IntBuffer
import java.nio.ShortBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

/** An ARGB_8888 bitmap's pixels as memory: R, G, B, A, whatever the machine's own order (Bitmap.Config.ARGB_8888's documentation). */
@RunWith(AndroidJUnit4::class)
class BitmapPixelsTest {
  private fun bitmap(vararg colors: Int, config: Bitmap.Config = Bitmap.Config.ARGB_8888) =
    Bitmap.createBitmap(colors.size, 1, config).apply { colors.forEachIndexed { x, c -> setPixel(x, 0, c) } }

  private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

  private fun ByteBuffer.all() = ByteArray(capacity()) { get(it) }

  private val colors = intArrayOf(Color.RED, Color.GREEN, Color.BLUE, Color.rgb(1, 2, 3))
  private val memory = bytes(255, 0, 0, 255, 0, 255, 0, 255, 0, 0, 255, 255, 1, 2, 3, 255)

  @Test
  fun bytesBecomeColors() {
    for (src in listOf(ByteBuffer.wrap(memory), ByteBuffer.wrap(memory).asReadOnlyBuffer(), ByteBuffer.allocateDirect(16).put(memory).rewind())) {
      val bitmap = Bitmap.createBitmap(4, 1, Bitmap.Config.ARGB_8888)
      bitmap.copyPixelsFromBuffer(src)
      assertArrayEquals(colors, IntArray(4) { bitmap.getPixel(it, 0) })
      assertEquals(16, src.position())
      assertArrayEquals(memory, (src as ByteBuffer).all())  // the app's buffer stays as it was
    }
  }

  @Test
  fun colorsBecomeBytes() {
    for (dst in listOf(ByteBuffer.allocate(16), ByteBuffer.allocateDirect(16))) {
      bitmap(*colors).copyPixelsToBuffer(dst)
      assertArrayEquals(memory, dst.all())
      assertEquals(16, dst.position())
    }
  }

  @Test
  fun aHalfTransparentPixelIsPremultiplied() {
    val dst = ByteBuffer.allocate(4)
    bitmap(Color.argb(128, 255, 0, 0)).copyPixelsToBuffer(dst)
    assertArrayEquals(bytes(128, 0, 0, 128), dst.all())
  }

  @Test
  fun viewsOfOtherTypesMoveTheSameBytes() {
    for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
      for (view in listOf<(ByteBuffer) -> Buffer>(ByteBuffer::asIntBuffer, ByteBuffer::asShortBuffer)) {
        val out = ByteBuffer.allocateDirect(16).order(order)
        bitmap(*colors).copyPixelsToBuffer(view(out).also { it.position(0) })
        assertArrayEquals("$order", memory, out.all())
        val back = Bitmap.createBitmap(4, 1, Bitmap.Config.ARGB_8888)
        val src = view(out)
        back.copyPixelsFromBuffer(src)
        assertArrayEquals("$order", colors, IntArray(4) { back.getPixel(it, 0) })
        assertEquals(src.capacity(), src.position())
      }
    }
    val ints = IntBuffer.allocate(1)
    bitmap(Color.RED).copyPixelsToBuffer(ints)
    assertEquals(0xff0000ff.toInt(), ints[0])
    val shorts = ShortBuffer.allocate(2)
    bitmap(Color.RED).copyPixelsToBuffer(shorts)
    assertEquals(listOf(0x00ff.toShort(), 0xff00.toShort()), listOf(shorts[0], shorts[1]))
  }

  @Test
  fun theBuffersPositionIsWhereItStarts() {
    val buffer = ByteBuffer.allocate(12).apply { position(4) }
    bitmap(Color.RED).copyPixelsToBuffer(buffer)
    assertEquals(8, buffer.position())
    assertArrayEquals(bytes(0, 0, 0, 0, 255, 0, 0, 255, 0, 0, 0, 0), buffer.all())
    buffer.position(4)
    val back = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
    back.copyPixelsFromBuffer(buffer)
    assertEquals(Color.RED, back.getPixel(0, 0))
    assertEquals(8, buffer.position())
  }

  @Test
  fun aBufferTooSmallIsRefused() {
    assertThrows(RuntimeException::class.java) { bitmap(*colors).copyPixelsToBuffer(ByteBuffer.allocate(15)) }
    assertThrows(RuntimeException::class.java) { bitmap(*colors).copyPixelsFromBuffer(ByteBuffer.allocate(15)) }
  }

  @Test
  fun aBitmapOfTwoBytesAPixelIsAsItWas() {
    val dst = ByteBuffer.allocate(2).order(ByteOrder.nativeOrder())
    bitmap(Color.RED, config = Bitmap.Config.RGB_565).copyPixelsToBuffer(dst)
    assertEquals(0xf800.toShort(), dst.getShort(0))
  }

  @Test
  fun aRenderedFramesPlaneHasTheSameOrder() {
    val reader = ImageReader.newInstance(20, 10, PixelFormat.RGBA_8888, 2)
    val node = RenderNode("red").apply { setPosition(0, 0, 20, 10) }
    node.beginRecording().drawColor(Color.RED)
    node.endRecording()
    val renderer = HardwareRenderer()
    try {
      renderer.setSurface(reader.surface)
      renderer.setContentRoot(node)
      renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw()
      var image: Image? = null
      val deadline = System.currentTimeMillis() + 10_000
      while (image == null && System.currentTimeMillis() < deadline) image = reader.acquireNextImage() ?: null.also { Thread.sleep(10) }
      image!!.use {
        val plane = it.planes[0]
        val pixels = plane.buffer
        assertArrayEquals(bytes(255, 0, 0, 255), ByteArray(4) { i -> pixels[i] })
        assertSame(pixels, plane.buffer)
      }
    } finally {
      renderer.destroy()
      reader.close()
    }
  }
}
