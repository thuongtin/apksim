package dev.apksim.composeapp

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Parcel
import android.os.Process
import android.os.SharedMemory
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ReadOnlyBufferException
import java.nio.file.Files
import java.nio.file.attribute.UserDefinedFileAttributeView
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test
import org.junit.runner.RunWith

/** Framework natives whose default answer (0, null) misled the code that asked, found by the `gaps` tripwire in CI. */
@RunWith(AndroidJUnit4::class)
class FrameworkNativesTest {
  private val context = ApplicationProvider.getApplicationContext<Context>()

  /**
   * A view group looks for the child under a mouse event at its cursor position, not at its pointer's. Unanswered, that
   * was (0, 0): a wheel over a list below a toolbar went to the toolbar, or to nothing.
   */
  @Test
  fun aMouseWheelReachesTheViewUnderIt() {
    val hits = mutableListOf<String>()
    val root = FrameLayout(context)
    fun child(name: String, top: Int) = root.addView(View(context).apply {
      setOnGenericMotionListener { _, e -> hits += "$name ${e.x.toInt()},${e.y.toInt()}"; true }
    }, FrameLayout.LayoutParams(100, 50).apply { topMargin = top })
    child("top", 0)
    child("below", 50)
    val exactly = { px: Int -> View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY) }
    root.measure(exactly(100), exactly(100))
    root.layout(0, 0, 100, 100)

    val now = SystemClock.uptimeMillis()
    val props = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE }
    val coords = MotionEvent.PointerCoords().apply { x = 40f; y = 80f; setAxisValue(MotionEvent.AXIS_VSCROLL, -1f) }
    val wheel = MotionEvent.obtain(now, now, MotionEvent.ACTION_SCROLL, 1, arrayOf(props), arrayOf(coords), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
    root.dispatchGenericMotionEvent(wheel)
    wheel.recycle()
    assertEquals(listOf("below 40,30"), hits)
  }

  /** getName and getCanonicalName were null for a codec made by type, where the API says they never are. */
  @Test
  fun aCodecMadeByTypeHasItsName() {
    val type = MediaFormat.MIMETYPE_AUDIO_AAC
    val listed = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder && type in it.supportedTypes }
    assumeNotNull(listed.firstOrNull())
    val codec = MediaCodec.createDecoderByType(type)
    try {
      assertNotNull(codec.name)
      assertNotNull("${codec.name} is not listed", listed.find { it.name == codec.name })
      assertNotNull(codec.canonicalName)
    } finally {
      codec.release()
    }
  }

  /** So does one whose type has no codec in apksim (a phone has all three; MediaCodecsTest has the encoders that are listed), and it is not a decoder's name for an encoder. */
  @Test
  fun aCodecOfAnotherTypeHasANameToo() {
    val decoders = MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.filter { !it.isEncoder }.map { it.name }
    fun check(what: String, codec: MediaCodec, encoder: Boolean) {
      try {
        assertNotNull("$what: name", codec.name)
        assertNotNull("$what: canonicalName", codec.canonicalName)
        if (encoder) assertFalse("$what is the decoder ${codec.name}", codec.name in decoders)
      } finally {
        codec.release()
      }
    }
    check("FLAC decoder", MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_FLAC), false)
    check("VP8 encoder", MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_VP8), true)
    check("FLAC encoder", MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_FLAC), true)
  }

  /** SharedMemory.isRegionReadOnly, which only the newest levels have. */
  private fun readOnly(memory: SharedMemory) =
    SharedMemory::class.java.methods.find { it.name == "isRegionReadOnly" }?.invoke(memory) as Boolean?

  private fun errno(what: String, expected: Int, call: () -> Any?) {
    val e = assertThrows(what, ErrnoException::class.java) { call() }
    assertEquals("$what: ${e.message}", OsConstants.errnoName(expected), OsConstants.errnoName(e.errno))
  }

  /** What setProtect took away stays away for every later map, also of the memory's copy read from a Parcel (issue 1058). */
  @Test
  fun aSharedMemoryMadeReadOnlyCannotBeMappedToWrite() {
    val (read, write) = OsConstants.PROT_READ to OsConstants.PROT_WRITE
    SharedMemory.create("apksim", 64).use { memory ->
      val before = memory.mapReadWrite()
      before.put(0, 7)
      assertTrue(memory.setProtect(read or write))
      assertFalse(readOnly(memory) ?: false)
      assertTrue(memory.setProtect(read))
      assertTrue(readOnly(memory) ?: true)
      errno("mapReadWrite", OsConstants.EPERM) { memory.mapReadWrite() }
      errno("map(PROT_WRITE)", OsConstants.EPERM) { memory.map(write, 0, 64) }
      assertFalse("protection given back", memory.setProtect(read or write))
      assertTrue(memory.setProtect(read))

      val after = memory.mapReadOnly()
      before.put(1, 8)  // a map made before keeps what it could do
      assertEquals(listOf<Byte>(7, 8), listOf(after[0], after[1]))
      assertTrue("a read-only map is a read-only buffer", after.isReadOnly)
      assertThrows(ReadOnlyBufferException::class.java) { after.put(0, 1) }

      val parcel = Parcel.obtain()
      memory.writeToParcel(parcel, 0)
      parcel.setDataPosition(0)
      val copy = SharedMemory.CREATOR.createFromParcel(parcel)
      parcel.recycle()
      errno("mapReadWrite of the copy", OsConstants.EPERM) { copy.mapReadWrite() }
      assertEquals(7.toByte(), copy.mapReadOnly()[0])
      SharedMemory.unmap(after)
      SharedMemory.unmap(before)

      assertTrue(memory.setProtect(OsConstants.PROT_NONE))
      errno("mapReadOnly of nothing", OsConstants.EPERM) { memory.mapReadOnly() }
    }
    // One made later, whose descriptor may have the first's number, starts with everything allowed.
    SharedMemory.create(null, 1).use { SharedMemory.unmap(it.mapReadWrite()) }
  }

  /** An app may "change" a file's owner to itself and its group to one of its own, and nothing else. */
  @Test
  fun chownTakesOnlyTheAppsOwnIds() {
    val file = File.createTempFile("owner", null, context.cacheDir)
    val own = Process.myUid()
    assertEquals("getuid, geteuid, getgid, getegid", List(4) { own }, listOf(Os.getuid(), Os.geteuid(), Os.getgid(), Os.getegid()))
    RandomAccessFile(file, "rw").use { open ->
      val calls = listOf<Pair<String, (Int, Int) -> Unit>>(
        "chown" to { u, g -> Os.chown(file.path, u, g) },
        "lchown" to { u, g -> Os.lchown(file.path, u, g) },
        "fchown" to { u, g -> Os.fchown(open.fd, u, g) })
      for ((name, call) in calls) {
        call(own, own)
        call(-1, own)
        call(own, -1)
        call(-1, -1)
        call(Os.getuid(), Os.getgid())
        errno("$name to root", OsConstants.EPERM) { call(0, -1) }
        errno("$name to another app", OsConstants.EPERM) { call(own + 1, own) }
        errno("$name to root's group", OsConstants.EPERM) { call(-1, 0) }
        // A file takes the owner another of the app's has, as code that replaces a file gives it.
        for (s in listOf(Os.stat(file.path), Os.lstat(file.path), Os.fstat(open.fd), Os.stat(context.cacheDir.path))) {
          assertEquals("st_uid", own, s.st_uid)
          call(s.st_uid, if (s.st_gid == Os.stat(file.path).st_gid) s.st_gid else -1)
        }
      }
      assertEquals("the system's files are root's", 0, Os.stat("/system").st_uid)
      for (path in listOf("/proc/self", "/proc/self/stat")) assertEquals("$path is the process's own", own, Os.stat(path).st_uid)
      FileInputStream("/proc/self/stat").use { assertEquals("/proc/self/stat, open", own, Os.fstat(it.fd).st_uid) }
      for (path in listOf("/dev/urandom", "/etc/hosts")) {
        FileInputStream(path).use { assertEquals("$path, open", 0, Os.fstat(it.fd).st_uid) }
        assertEquals(path, 0, Os.stat(path).st_uid)
      }
    }
    file.delete()
    errno("chown of nothing", OsConstants.ENOENT) { Os.chown(file.path, own, own) }
    errno("lchown of nothing", OsConstants.ENOENT) { Os.lchown(file.path, 0, 0) }
    errno("fchown of a closed file", OsConstants.EBADF) { Os.fchown(FileDescriptor(), own, own) }
  }

  /** The mode through a descriptor is the file's, as Os.chmod's. */
  @Test
  fun fchmodAppliesTheMode() {
    val file = File.createTempFile("mode", null, context.cacheDir)
    try {
      // Owner bits only: file.canWrite() stays true as root in a container, and group/other stay what the host gave.
      fun owner() = Files.getPosixFilePermissions(file.toPath()).map { it.name }.filter { it.startsWith("OWNER_") }.toSet()
      RandomAccessFile(file, "rw").use { open ->
        Os.fchmod(open.fd, 0b100_000_000)  // 0400
        assertEquals(setOf("OWNER_READ"), owner())
        Os.fchmod(open.fd, 0b110_000_000)  // 0600
        assertEquals(setOf("OWNER_READ", "OWNER_WRITE"), owner())
      }
    } finally {
      file.delete()
    }
    errno("fchmod of a closed file", OsConstants.EBADF) { Os.fchmod(FileDescriptor(), 0b110_000_000) }
  }

  @Test
  fun extendedAttributesAreKeptWithTheFile() {
    val file = File.createTempFile("attributes", null, context.cacheDir)
    val folder = File(file.path + ".dir").apply { mkdir() }
    val (one, two) = "user.one" to "user.two"
    val (create, replace) = 1 to 2  // Linux's; OsConstants.XATTR_CREATE and XATTR_REPLACE are hidden
    for (path in listOf(file.path, folder.path)) {
      fun names() = Os.listxattr(path).filter { !it.startsWith("security.") }.sorted()  // a device lists SELinux's
      assertEquals(emptyList<String>(), names())
      errno("getxattr of none", OsConstants.ENODATA) { Os.getxattr(path, one) }
      errno("removexattr of none", OsConstants.ENODATA) { Os.removexattr(path, one) }
      errno("XATTR_REPLACE of none", OsConstants.ENODATA) { Os.setxattr(path, one, byteArrayOf(1), replace) }
      Os.setxattr(path, one, byteArrayOf(1, 0, -1), create)
      errno("XATTR_CREATE again", OsConstants.EEXIST) { Os.setxattr(path, one, byteArrayOf(2), create) }
      assertArrayEquals(byteArrayOf(1, 0, -1), Os.getxattr(path, one))
      Os.setxattr(path, one, byteArrayOf(3), replace)
      Os.setxattr(path, two, byteArrayOf(), 0)
      assertArrayEquals(byteArrayOf(3), Os.getxattr(path, one))
      assertArrayEquals(byteArrayOf(), Os.getxattr(path, two))
      assertEquals(listOf(one, two), names())
      // Other namespaces are the system's.
      errno("trusted.", OsConstants.EPERM) { Os.setxattr(path, "trusted.x", byteArrayOf(1), 0) }
      errno("trusted.", OsConstants.ENODATA) { Os.getxattr(path, "trusted.x") }
      errno("no namespace", OsConstants.EOPNOTSUPP) { Os.setxattr(path, "x", byteArrayOf(1), 0) }
      errno("an unknown flag", OsConstants.EINVAL) { Os.setxattr(path, one, byteArrayOf(1), 4) }
      errno("a name too long", OsConstants.ERANGE) { Os.setxattr(path, "user." + "x".repeat(300), byteArrayOf(1), 0) }
      Os.removexattr(path, one)
      assertEquals(listOf(two), names())
    }
    val moved = File(file.path + ".moved")
    assertTrue(file.renameTo(moved))
    assertEquals("an attribute goes with its file", 0, Os.getxattr(moved.path, two).size)
    assertTrue(moved.setWritable(false))
    errno("setxattr of a read-only file", OsConstants.EACCES) { Os.setxattr(moved.path, one, byteArrayOf(1), 0) }
    moved.delete()
    folder.delete()
    errno("getxattr of no file", OsConstants.ENOENT) { Os.getxattr(moved.path, two) }
    errno("setxattr of no file", OsConstants.ENOENT) { Os.setxattr(moved.path, two, byteArrayOf(1), 0) }
    errno("listxattr of no file", OsConstants.ENOENT) { Os.listxattr(moved.path) }
  }

  /** What apksim notes on a file put on /sdcard from outside (MediaStore's owner) is in no device's list, nor the app's to take off. */
  @Test
  fun apksimsMarkOnAPushedFileIsNotTheApps() {
    val file = File.createTempFile("pushed", null, context.cacheDir)
    val host = Files.getFileAttributeView(file.toPath(), UserDefinedFileAttributeView::class.java)
    assumeNotNull(host)  // a device has none
    host.write("apksim.pushed", ByteBuffer.wrap(byteArrayOf(1)))
    val mark = "user.apksim.pushed"
    assertEquals(emptyList<String>(), Os.listxattr(file.path).toList())
    errno("getxattr", OsConstants.ENODATA) { Os.getxattr(file.path, mark) }
    errno("removexattr", OsConstants.ENODATA) { Os.removexattr(file.path, mark) }
    errno("setxattr", OsConstants.EPERM) { Os.setxattr(file.path, mark, byteArrayOf(), 0) }
    assertEquals(listOf("apksim.pushed"), host.list())
    file.delete()
  }

  /**
   * libcore.io.Memory as protobuf's Java runtime takes it, by reflection, for direct and native memory. It had no
   * shadow: a poke wrote nothing and a peek was 0.
   */
  @Test
  fun libcoreMemoryReadsAndWritesByAddress() {
    val memory = Class.forName("libcore.io.Memory")
    val long = Long::class.javaPrimitiveType!!
    val int = Int::class.javaPrimitiveType!!
    val boolean = Boolean::class.javaPrimitiveType!!
    fun call(name: String, types: List<Class<*>>, vararg args: Any?) = memory.getMethod(name, *types.toTypedArray()).invoke(null, *args)
    fun poke(name: String, type: Class<*>, at: Long, value: Any) = call("poke$name", listOf(long, type, boolean), at, value, false)
    fun peek(name: String, at: Long, swap: Boolean = false) = call("peek$name", listOf(long, boolean), at, swap)

    val unsafeClass = Class.forName("sun.misc.Unsafe")
    val unsafe = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
    val base = unsafeClass.getMethod("allocateMemory", long).invoke(unsafe, 64L) as Long
    try {
      val byteAt = unsafeClass.getMethod("getByte", long)
      call("pokeByte", listOf(long, Byte::class.javaPrimitiveType!!), base, 0x7F.toByte())
      assertEquals("pokeByte is seen by Unsafe", 0x7F.toByte(), byteAt.invoke(unsafe, base))
      assertEquals(0x7F.toByte(), call("peekByte", listOf(long), base))

      poke("Long", long, base + 1, 0x0102030405060708L)  // not aligned
      assertEquals("little endian", 8.toByte(), byteAt.invoke(unsafe, base + 1))
      assertEquals(0x0102030405060708L, peek("Long", base + 1))
      assertEquals(0x0807060504030201L, peek("Long", base + 1, swap = true))
      poke("Int", int, base + 16, 0x01020304)
      assertEquals(0x01020304, peek("Int", base + 16))
      poke("Short", Short::class.javaPrimitiveType!!, base + 24, 0x0102.toShort())
      assertEquals(0x0201.toShort(), peek("Short", base + 24, swap = true))

      val bytes = ByteArray(8) { it.toByte() }
      call("pokeByteArray", listOf(long, ByteArray::class.java, int, int), base + 32, bytes, 2, 5)
      val read = ByteArray(6)
      call("peekByteArray", listOf(long, ByteArray::class.java, int, int), base + 32, read, 1, 5)
      assertArrayEquals(byteArrayOf(0, 2, 3, 4, 5, 6), read)

      call("pokeIntArray", listOf(long, IntArray::class.java, int, int, boolean), base + 40, intArrayOf(1, 2, 3), 1, 2, true)
      assertEquals("swapped as it is written", 2 shl 24, peek("Int", base + 40))
      val ints = IntArray(3)
      call("peekIntArray", listOf(long, IntArray::class.java, int, int, boolean), base + 40, ints, 1, 2, true)
      assertArrayEquals(intArrayOf(0, 2, 3), ints)
    } finally {
      unsafeClass.getMethod("freeMemory", long).invoke(unsafe, base)
    }
  }

  /** The two between arrays: libcore's own bulk copies, and memmove, whose sides may be one array and overlap. */
  @Test
  fun libcoreMemoryCopiesBetweenArraysAndBuffers() {
    val memory = Class.forName("libcore.io.Memory")
    val int = Int::class.javaPrimitiveType!!
    val any = Any::class.java
    val memmove = memory.getMethod("memmove", any, int, any, int, Long::class.javaPrimitiveType!!)
    val bytes = ByteArray(6) { it.toByte() }
    memmove.invoke(null, bytes, 1, bytes, 0, 4L)
    assertArrayEquals(byteArrayOf(0, 0, 1, 2, 3, 5), bytes)
    val direct = ByteBuffer.allocateDirect(8).apply { position(3) }
    memmove.invoke(null, direct, 2, bytes, 2, 3L)
    assertEquals("from the buffer's start, not its position", listOf<Byte>(1, 2, 3), (2..4).map { direct.get(it) })

    val boolean = Boolean::class.javaPrimitiveType!!
    val shorts = ShortArray(3)
    memory.getMethod("unsafeBulkGet", any, int, int, ByteArray::class.java, int, int, boolean)
      .invoke(null, shorts, 1, 4, byteArrayOf(9, 1, 2, 3, 4), 1, 2, true)
    assertArrayEquals("elements in the array, bytes in the source", shortArrayOf(0, 0x0102, 0x0304), shorts)
    val packed = ByteArray(5)
    memory.getMethod("unsafeBulkPut", ByteArray::class.java, int, int, any, int, int, boolean)
      .invoke(null, packed, 1, 4, shorts, 1, 2, false)
    assertArrayEquals(byteArrayOf(0, 2, 1, 4, 3), packed)
  }
}
