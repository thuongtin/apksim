package dev.apksim.composeapp

import android.database.sqlite.SQLiteDatabase
import android.graphics.SurfaceTexture
import android.icu.util.ULocale
import android.icu.util.VersionInfo
import android.os.Build
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SharedMemory
import android.system.ErrnoException
import android.system.OsConstants
import android.view.Surface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith

/**
 * The native loader fixture (testapks/loader-fixture/loaderfixture.c): the stack guard read through the thread
 * pointer, thread-local variables on several threads, barriers, mutexes and condition variables at 4 mod 8, thread attributes
 * and setjmp/longjmp and zlib (imported from libz.so), as Android code uses them. Each passes on a device; on the Mac and in both Linux images (arm64
 * and x86_64) they check the loader and the bionic shims. A broken stack guard aborts the process instead of failing.
 */
@RunWith(AndroidJUnit4::class)
class NativeLoaderTest {
  // A broken barrier, wait or join would hang: the watchdog then ends the process and instrument.py runs the rest.
  @get:Rule val timeout: Timeout = Timeout.seconds(60)

  // A library loaded first as another's dependency, then by the app: ART runs its JNI_OnLoad then (fbjni under React
  // Native's SoLoader registers its natives there). apksim ran it only for a library not loaded before. The parent has its
  // own JNI_OnLoad, so nothing but the child's load can register childValue.
  @Test fun jniOnLoadRunsForALibraryFirstLoadedAsADependency() {
    OnLoadFixture.loadParentThenChild()
    assertEquals(false, OnLoadFixture.probeInitialized)
    assertEquals(42, OnLoadFixture.childValue())
    assertEquals(43, OnLoadFixture.parentValue())
  }

  // A library without a JNI_OnLoad gets the first one of those it needs, breadth first: ART asks bionic's dlsym, which
  // looks through them all (issue 1135: a Swift app's own library has none, and Skip's bridge under it does). It runs once
  // for each library that Java loads, so again when the one that has it, or another that needs it, is loaded too.
  @Test fun jniOnLoadOfADependencyRunsForALibraryWithout() {
    assertEquals("has its own", listOf("own"), OnLoadDepsFixture.load("own"))
    assertEquals("needs mid, which needs deep, and near", listOf("near"), OnLoadDepsFixture.load("root"))
    assertEquals("loaded before", emptyList<String>(), OnLoadDepsFixture.load("root"))
    assertEquals("needs deep", listOf("deep"), OnLoadDepsFixture.load("mid"))
    assertEquals("first load from Java", listOf("near"), OnLoadDepsFixture.load("near"))
    assertEquals("first load from Java", listOf("deep"), OnLoadDepsFixture.load("deep"))
    for (name in listOf("own", "mid", "near", "deep")) assertEquals(emptyList<String>(), OnLoadDepsFixture.load(name))
  }

  // ART reads what JNI_OnLoad returns: a library that says no is not loaded, then or later, and an app with a fallback for
  // that (or a loader helper that tries again) needs the UnsatisfiedLinkError. A version there is none of counts as no.
  @Test fun aJniOnLoadThatFailsFailsTheLoad() {
    for ((name, why) in listOf(
      "err" to "JNI_ERR returned from JNI_OnLoad in ",
      "version" to "Bad JNI version returned from JNI_OnLoad in ",
      "throws" to "JNI_ERR returned from JNI_OnLoad in ",  // in place of its own exception
    )) {
      OnLoadResultFixture.runs = 0
      val first = OnLoadResultFixture.load(name)
      assertTrue("$name: $first", first is UnsatisfiedLinkError && first.message!!.startsWith(why))
      val again = OnLoadResultFixture.load(name)
      assertTrue("$name again: $again", again is UnsatisfiedLinkError && again.message!!.startsWith("JNI_OnLoad failed on a previous attempt"))
      assertEquals("$name: runs", 1, OnLoadResultFixture.runs)
    }
    OnLoadResultFixture.runs = 0
    assertEquals("from JNI_OnLoad", (OnLoadResultFixture.load("pending") as? IllegalStateException)?.message)
    assertEquals("loaded all the same", null, OnLoadResultFixture.load("pending"))
    assertEquals("pending: runs", 1, OnLoadResultFixture.runs)
  }

  // @CriticalNative: the function gets the method's arguments and nothing else. HotSpot's call has JNIEnv* and the class
  // first, which MapLibre took for the size and the pointer it was given (StreetComplete ended at its first allocation).
  @Test fun criticalNativesGetTheirArgumentsAlone() {
    assertEquals(7, CriticalFixture.none())
    assertEquals(4100002L, CriticalFixture.two(4100, 2))
    assertEquals(4100002L, CriticalFixture.exported(4100, 2))
    assertEquals(4100002L, CriticalFixture.plain(4100, 2))
    assertEquals(4100002L, CriticalFixture.fast(4100, 2))
    assertEquals(-80000000L + 7000000 + 100000 + 50000 - 4000 - 300 - 20 + 1, CriticalFixture.eight(1, -2, -3, -4, 5.toChar(), true, 7, -8))
    assertEquals(123456788992L, CriticalFixture.twelve(1, 2, 3, 4, 5, 6, 7, 8, 9, 0, -1, 2))
    assertEquals(12345678901.0, CriticalFixture.floats(1f, 2.0, 3.0, 4.0, 5, 6.0, 7.0, 8.0, 9.0, 0.0, 1f), 0.0)
    val mixed = CriticalFixture.mixed(1, 2, 3, 4, 5, 6, 7.0, 8.0, 9.0, 10.0, 11.0, 12.0, 13.0, 14.0, 15.5f, -16, 17, 18.5, -19)
    assertEquals(1048270.0, mixed, 0.0)
  }

  // 55 arguments, most of them on the stack after JNIEnv* and the class are dropped: called by both bindings. apksim passes
  // as many as a method can have; the refusal of a method it cannot call is critical-thunk-check.sh's, forced on Linux.
  @Test fun criticalNativesOfManyArgumentsAreCalled() {
    fun many() = CriticalFixture.many(
      1, 2, 3, 4, 5, 6, 7, 8, 9, 10,
      11, 12, 13, 14, 15, 16, 17, 18, 19, 20,
      21, 22, 23, 24, 25, 26, 27, 28, 29, 30,
      31, 32, 33, 34, 35, 36, 37, 38, 39, 40,
      41, 42, 43, 44, 45, 46, 47, 48, 49, 50,
      51, 52, 53, 54, 55)
    fun exported() = CriticalFixture.manyExported(
      1, 2, 3, 4, 5, 6, 7, 8, 9, 10,
      11, 12, 13, 14, 15, 16, 17, 18, 19, 20,
      21, 22, 23, 24, 25, 26, 27, 28, 29, 30,
      31, 32, 33, 34, 35, 36, 37, 38, 39, 40,
      41, 42, 43, 44, 45, 46, 47, 48, 49, 50,
      51, 52, 53, 54, 55)
    val calls = CriticalFixture.manyCalls()
    assertEquals(null, CriticalFixture.manyRefused())
    val sum = (1L..55L).sumOf { it * it }
    assertEquals(listOf(sum, sum), listOf(many(), exported()))
    assertEquals(7, CriticalFixture.beside())
    assertEquals(calls + 2, CriticalFixture.manyCalls())
  }

  // Exported Java_* functions in direct and transitive DT_NEEDED dependencies are bound when their dependent library is
  // loaded (matching ART's FindNativeMethod -> bionic dlsym(handle)), with the loaded library taking precedence over its
  // dependencies. The child's JNI_OnLoad runs too, as the parent has none.
  @Test fun javaSymbolsInDtNeededDependenciesAreBound() {
    DepJavaFixture.loadParentOnly()
    // Load an unrelated library afterwards exporting depjava_grand_helper (999) so dlsym(parent_handle, ...) can only
    // return 30 by searching parent's DT_NEEDED local group rather than falling back to newest-first global lookup.
    DepJavaFixture.loadOther()
    assertEquals(10, DepJavaFixture.parentValue())
    assertEquals(20, DepJavaFixture.childValue())
    assertEquals(30, DepJavaFixture.grandValue())
    assertEquals(1, DepJavaFixture.shadowedValue())
    assertEquals(30, DepJavaFixture.dlsymHandleDep())
    // A failed JNI request must leave the exception for the caller and allow the next load.
    assertThrows(UnsatisfiedLinkError::class.java) { DepJavaFixture.reload("missing_depjava_fixture", false) }
    DepJavaFixture.reload("depjavaparent", false)
    assertThrows(UnsatisfiedLinkError::class.java) { DepJavaFixture.tailLoad("missing_depjava_fixture", false) }
    DepJavaFixture.tailLoad("depjavaparent", false)
    DepJavaFixture.tailRuntimeLoad("depjavaparent", false)
    val dir = InstrumentationRegistry.getInstrumentation().targetContext.applicationInfo.nativeLibraryDir
    for (form in 0..2) assertEquals("libdepjavaparent.so", DepJavaFixture.mapped("depjavaparent", form))
    val so = File(dir, DepJavaFixture.mapped("depjavaparent", 2))
    if (so.isFile) {
      DepJavaFixture.reload(so.absolutePath, true)
      DepJavaFixture.tailLoad(so.absolutePath, true)
      DepJavaFixture.tailRuntimeLoad(so.absolutePath, true)
    }
  }

  // The loaded library has no JNI_OnLoad and one it needs has: ART finds JNI_OnLoad with dlsym(handle) as well, so it runs
  // that one (WebRTC's in a messaging app is in such a library), and again when the app loads the other itself.
  @Test fun jniOnLoadOfALibraryTheLoadedOneNeedsRunsForIt() {
    DepJavaFixture.loadParentOnly()
    DepJavaFixture.childOnLoads.let { assertTrue("ran $it times", it == 1 || it == 2) }  // 2: this test's second run in the process
    DepJavaFixture.loadChild()
    assertEquals(2, DepJavaFixture.childOnLoads)
    DepJavaFixture.loadParentOnly()
    DepJavaFixture.loadChild()
    assertEquals(2, DepJavaFixture.childOnLoads)
  }

  // Loading a dependent library afterwards must not re-bind an already-loaded dependency's Java_* export over a
  // function registered via RegisterNatives in that dependency's JNI_OnLoad. The dependent library has its own JNI_OnLoad:
  // else the dependency's would run again and register the function anew.
  // libdepjavareg.so also registers a tail-calling native on DepJavaFreshTail from JNI_OnLoad without initializing it.
  @Test fun rebindingDependencyDoesNotOverwriteRegisterNatives() {
    DepJavaFixture.loadReg()
    assertFalse("RegisterNatives initialized DepJavaFreshTail", DepJavaFixture.freshTailInitialized)
    assertThrows(UnsatisfiedLinkError::class.java) { DepJavaFreshTail.tailLoad("missing_depjava_fixture", false) }
    assertTrue(DepJavaFixture.freshTailInitialized)
    DepJavaFreshTail.tailLoad("depjavareg", false)
    val dir = InstrumentationRegistry.getInstrumentation().targetContext.applicationInfo.nativeLibraryDir
    val so = File(dir, System.mapLibraryName("depjavareg"))
    if (so.isFile) DepJavaFreshTail.tailLoad(so.absolutePath, true)
    assertEquals(200, DepJavaFixture.registeredOverride())
    DepJavaFixture.loadRegUser()
    assertEquals(200, DepJavaFixture.registeredOverride())
    assertEquals(201, DepJavaFixture.regUserValue())
  }

  // A library may replace the thread's JNI function table (a messaging app's JNI monitor does). FindClass and ATrace do
  // not go through it on a device; apksim's called the library's variadic functions in the Mac's calling convention, and
  // the process died of SIGSEGV. The trace is for ATrace, whose calls do nothing without one.
  @Test fun aLibraryMayReplaceTheThreadsJniTable() {
    fun shell(command: String) {
      val fd = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
      ParcelFileDescriptor.AutoCloseInputStream(fd).use { it.readBytes() }
    }
    shell("atrace --async_start app")
    try {
      assertEquals(0, HookedJniFixture.check())
      // A device's atrace traces no app it was not given the name of.
      if (Build.FINGERPRINT == "robolectric") assertTrue("no trace was on", HookedJniFixture.traced())
    } finally {
      shell("atrace --async_stop")
    }
  }

  // A JNI method that failed ends its trace section and frees what it holds with its exception pending, and its caller
  // gets it: on a device none of these functions touch JNI. apksim's call Java, and cleared the app's exception with
  // their own. On a new thread with a Looper: ALooper_forThread asks Java at a thread's first call.
  @Test fun ndkCallsLeaveTheAppsPendingExceptionAlone() {
    fun shell(command: String) {
      val fd = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
      ParcelFileDescriptor.AutoCloseInputStream(fd).use { it.readBytes() }
    }
    val assets = InstrumentationRegistry.getInstrumentation().targetContext.assets
    val wrong = mutableListOf<String>()
    shell("atrace --async_start app")
    try {
      if (Build.FINGERPRINT == "robolectric") assertTrue("no trace is running", PendingFixture.traced())
      val thread = Thread {
        Looper.prepare()
        for (name in PendingFixture.functions) {
          val own = IllegalStateException("the app's own")
          val worked = BooleanArray(1)
          val thrown = runCatching { PendingFixture.call(name, own, assets, worked) }.exceptionOrNull()
          if (thrown !== own) wrong += "$name lost the exception ($thrown)"
          if (!worked[0]) wrong += "$name did not work"
        }
      }
      thread.start()
      thread.join()
    } finally {
      shell("atrace --async_stop")
    }
    assertEquals(emptyList<String>(), wrong)
  }

  // Apps that carry no ICU of their own (SQLite builds, a messenger's text code) take the device's: any app may open
  // libicuuc.so and libicui18n.so, whose names have the version android.icu has. apksim had neither, and one of them
  // called through the empty table that left it.
  @Test fun theDevicesIcuIsThere() {
    assumeTrue(mac || System.getProperties().stringPropertyNames().none { it.startsWith("apksim.") })
    val defaults = arrayOfNulls<String>(2)
    assertEquals("", IcuFixture.check(VersionInfo.ICU_VERSION.major, defaults))
    assertEquals(ULocale.forLocale(Locale.getDefault()).name, defaults[0])
    assertEquals(TimeZone.getDefault().id, defaults[1])
  }

  // SQLite builds with a tokenizer of ICU's (WCDB) read the version off the data file's name, and open no database without it.
  @Test fun theIcuDataIsInItsFolder() {
    val version = VersionInfo.ICU_VERSION.major
    val module = "/apex/com.android.i18n/etc/icu"
    for (folder in listOf("/system/usr/icu", module)) {
      assertEquals(folder, version, IcuFixture.dataVersion(folder))
      val file = File(folder, "icudt${version}l.dat")
      assertEquals("$module/${file.name}", file.canonicalPath)
      // ICU's header: the magic numbers after its own size, and what the data is.
      val header = file.inputStream().use { it.readNBytes(16) }
      assertEquals("da27", "%02x%02x".format(header[2], header[3]))
      assertEquals("CmnD", String(header, 12, 4, Charsets.ISO_8859_1))
      // Not in the Linux image, as with CaFolderTest's folders.
      if (mac || System.getProperties().stringPropertyNames().none { it.startsWith("apksim.") }) assertFalse("$file can be changed", file.canWrite())
    }
  }

  // FindClass from a native method, long after JNI_OnLoad (React Native's merged library registers each part's natives so):
  // ART loads the class and leaves it uninitialized. HotSpot's initializes it (issue 1131).
  @Test fun findClassFromANativeMethodDoesNotInitialize() {
    OnLoadFixture.loadParentThenChild()
    assertTrue(OnLoadFixture.findClassOnNativeThread("android/os/Bundle"))
    // On a thread the library attached a device has no app classes (its system loader is asked), apksim the app's.
    val foundOnThread = OnLoadFixture.findClassOnNativeThread("dev/apksim/composeapp/LaterProbe")
    assertEquals(android.os.Build.FINGERPRINT == "robolectric", foundOnThread)
    assertFalse("initialized from a native thread", OnLoadFixture.laterProbeInitialized)
    val found = OnLoadFixture.findClass("dev/apksim/composeapp/LaterProbe")
    assertFalse("initialized", OnLoadFixture.laterProbeInitialized)
    assertEquals(LaterProbe::class.java, found)
    assertEquals(Array<LaterProbe>::class.java, OnLoadFixture.findClass("[Ldev/apksim/composeapp/LaterProbe;"))
    assertEquals(IntArray::class.java, OnLoadFixture.findClass("[I"))
    assertEquals(String::class.java, OnLoadFixture.findClass("java/lang/String"))
    val missing = assertThrows(Throwable::class.java) { OnLoadFixture.findClass("dev/apksim/composeapp/NoSuchClass") }
    assertTrue("$missing", missing is ClassNotFoundException || missing is NoClassDefFoundError)
    LaterProbe()
    assertTrue(OnLoadFixture.laterProbeInitialized)
  }

  // NewObjectArray's class is another that HotSpot initializes and ART does not.
  @Test fun aNativeMethodsArrayDoesNotInitializeItsClass() {
    OnLoadFixture.loadParentThenChild()
    val empty = OnLoadFixture.newArray(ElementProbe::class.java, 2, null)
    assertFalse("initialized", OnLoadFixture.elementInitialized)
    assertEquals(Array<ElementProbe>::class.java, empty.javaClass)
    assertEquals(listOf(null, null), empty.toList())
    val element = ElementProbe()
    assertEquals(listOf(element, element, element), OnLoadFixture.newArray(ElementProbe::class.java, 3, element).toList())
    assertEquals(Array<IntArray>::class.java, OnLoadFixture.newArray(IntArray::class.java, 0, null).javaClass)
  }

  // An ELF library that wraps JNIEnv->functions with an Android-compiled forwarding table gets no host-ABI variadic call
  // from FindClass, NewObjectArray, RegisterNatives and ATrace_*. Here FindClass, NewObjectArray and ATrace_* go through the
  // JVM's own table and never reach it (hooked-jni-table), so the one CallStatic*MethodA it sees is the question for the
  // @CriticalNative methods: 100, where upstream, which calls all of them through *env, has 305.
  @Test fun forwardedJniTableAvoidsVariadicCalls() {
    OnLoadFixture.loadParentThenChild()
    if (android.os.Build.FINGERPRINT == "robolectric") {
      val loader = android.content.Context::class.java.classLoader
      val nativeTrace = Class.forName("dev.apksim.NativeTrace", true, loader)
      val setEnabled = nativeTrace.getMethod("setEnabled", Boolean::class.javaPrimitiveType)
      val tracer = Class.forName("dev.apksim.trace.PerfettoTracer", true, loader)
      val wasEnabled = tracer.getField("enabled").getBoolean(null)
      if (!wasEnabled) setEnabled.invoke(null, true)
      try {
        assertEquals(100, OnLoadFixture.forwardedJniCalls(OnLoadFixture))
      } finally {
        if (!wasEnabled) setEnabled.invoke(null, false)
      }
    } else {
      assertEquals(0, OnLoadFixture.forwardedJniCalls(OnLoadFixture))
    }
  }

  // Issue 1131's deadlock: one thread holds a lock and looks up a class, whose initializer runs on another and waits
  // for that lock (ReactNativeJniCommonSoLoader.staticInit, taken by NativeArray's and NativeMap's initializers).
  @Test fun findClassDoesNotWaitForAnotherThreadsInitializer() {
    OnLoadFixture.loadParentThenChild()
    val lock = Any()
    val initializing = CountDownLatch(1)
    OnLoadFixture.onColdInitializer = Runnable {
      initializing.countDown()
      synchronized(lock) {}
    }
    val initializer = thread(start = false, isDaemon = true, name = "initializer") { ColdClass() }
    val lookup = thread(start = false, isDaemon = true, name = "lookup") {
      synchronized(lock) {
        initializer.start()
        initializing.await()
        OnLoadFixture.findClass("dev/apksim/composeapp/ColdClass")
      }
    }
    lookup.start()
    lookup.join(20_000)
    assertFalse("FindClass waits for the initializer, which waits for its caller's lock", lookup.isAlive)
    initializer.join(20_000)
    assertFalse(initializer.isAlive)
  }

  // A class may not be initialized before the superclass whose initializer registers its natives is done: FindClass
  // that initialized LateMiddle on the thread initializing LateBase let another make a LateLeaf (UnsatisfiedLinkError:
  // WritableNativeMap.initHybrid).
  @Test fun aSubclassIsNotUsableWhileItsBaseRegistersItsNatives() {
    OnLoadFixture.loadParentThenChild()
    val value = AtomicReference<Result<Int>?>()
    val other = thread(start = false, isDaemon = true, name = "other") { value.set(runCatching { LateLeaf().value() }) }
    OnLoadFixture.onBetweenLookups = Runnable {
      other.start()
      other.join(2_000)  // it waits for this thread to have initialized LateBase
    }
    LateBase()
    other.join(20_000)
    assertEquals(Result.success(77), value.get())
  }

  // Packaged libraries whose DT_SONAME differs from their filename (e.g. libfoo.so with DT_SONAME libfoo.so.1):
  // bare names (DT_NEEDED, bare dlopen) match already-loaded libraries by DT_SONAME (oldest/first-loaded winning on
  // duplicates), on-disk lookup is strictly by filename (no directory scan), and path loads deduplicate by file/inode
  // rather than matching another library's DT_SONAME.
  @Test fun dtNeededAndDlopenMatchLoadedLibrariesBySoname() {
    SonameFixture.loadDep1ThenUser1()
    assertEquals(43, SonameFixture.user1Value())
    assertEquals(42, SonameFixture.dlopenLoadedBySoname())
    // Duplicate DT_SONAME: the first-loaded library wins, matching bionic.
    SonameFixture.loadDep1Dup()
    assertEquals(42, SonameFixture.dlopenLoadedBySoname())
    // Unloaded libraries are not discovered on disk by DT_SONAME (matching bionic).
    assertEquals(1, SonameFixture.dlopenUnloadedBySoname())
    assertThrows(UnsatisfiedLinkError::class.java) { SonameFixture.loadUser2Only() }
    // Once preloaded by filename, DT_NEEDED and dlopen find it by DT_SONAME without double-init.
    SonameFixture.loadDep2()
    SonameFixture.loadUser2Only()
    assertEquals(99, SonameFixture.user2Value())
    assertEquals(99, SonameFixture.dlopenDep2BySoname())
    assertEquals(1, SonameFixture.dep2Inits())
    SonameFixture.loadDep2()
    assertEquals(1, SonameFixture.dep2Inits())
    // Path loads must not match another library's DT_SONAME: libsonameclash_v2.so carries DT_SONAME libsonameclash.so,
    // yet loading sonameclash must still map libsonameclash.so and run its JNI_OnLoad.
    SonameFixture.loadClashV2()
    assertEquals(2, SonameFixture.clashV2Value())
    assertFalse(SonameFixture.clashRealOnLoadRan)
    val dir = InstrumentationRegistry.getInstrumentation().targetContext.applicationInfo.nativeLibraryDir
    val clashPath = dir?.let { File(it, "libsonameclash.so") }
    if (clashPath != null && clashPath.isFile) {
      assertEquals(0, SonameFixture.dlopenClashSource(clashPath.path, true))
    }
    assertEquals(0, SonameFixture.dlopenClashSource("/data/app/fake/lib/arm64/libsonameclash.so", true))
    SonameFixture.loadClash()
    assertTrue(SonameFixture.clashRealOnLoadRan)
    assertEquals(1, SonameFixture.clashValue())
    if (clashPath != null && clashPath.isFile) {
      assertEquals(1, SonameFixture.dlopenClashSource(clashPath.path, true))
    }
    assertEquals(1, SonameFixture.dlopenClashSource("/data/app/fake/lib/arm64/libsonameclash.so", true))
    assertEquals(1, SonameFixture.dlopenClashSource("libsonameclash.so", true))
  }

  // dlsym(RTLD_NEXT) from an interposer (a library defining __cxa_throw or getpagesize that forwards to the real one):
  // the next definition, never the caller's own (issue 875: apksim's returned it, and the call recursed until the
  // stack overflowed). In a dependency of the caller, in a dependency of that, in a library opened RTLD_GLOBAL after
  // the caller (the first of two, ahead of the dependency's), then in the C library.
  @Test fun rtldNextSkipsTheCallersOwnDefinition() {
    OnLoadFixture.loadParentThenChild()
    assertEquals(107, OnLoadFixture.rtldNext())
    assertEquals(213, OnLoadFixture.rtldNextDeep())
    assertEquals(123, OnLoadFixture.rtldNextChain())
    assertEquals(301, OnLoadFixture.rtldNextLater())
    assertEquals("ok", LoaderFixture.check("rtldNext"))
  }

  // An import is the library's own, or that of one it needs, directly or not: never that of a library the app loaded
  // beside it (apksim took the newest definition in any library, a variable for a function among them).
  @Test fun importsAreLookedUpInWhatTheLibraryNeeds() {
    ScopeFixture.load()
    assertEquals("ok", ScopeFixture.check())
  }

  // The libraries one load brings are one group: a weak import of one finds a function of another, which it does not say
  // that it needs, because the library that was asked for needs both.
  @Test fun aLoadsLibrariesFindEachOther() {
    ScopeFixture.loadRoot()
    assertEquals(2, ScopeFixture.childsAnswer())
  }

  // An import that is not weak, of a function no library of the group has: a device refuses to load the library. Here a
  // library the app loaded before answers (999; a stub would answer -1), for the apps that leave out a DT_NEEDED.
  @Test fun aStrongImportFallsBackToTheAppsOtherLibraries() {
    assumeTrue(System.getProperties().stringPropertyNames().any { it.startsWith("apksim.") })
    ScopeFixture.loadOther()
    ScopeFixture.loadStray()
    assertEquals(999, ScopeFixture.callWhatIsNotNeeded())
  }

  // A function's name may be a variable's in a library that is needed (folly's pointers named as jemalloc's functions):
  // neither the call nor the question whether the function is there finds it. A device would jump into the variable.
  @Test fun aCallIsNeverBoundToAVariable() {
    assumeTrue(System.getProperties().stringPropertyNames().any { it.startsWith("apksim.") })
    ScopeFixture.load()
    ScopeFixture.loadLoose()
    assertEquals(-1, ScopeFixture.callWhatIsData())
    // Only its address is asked for, but the import says it is a function's.
    assertFalse(ScopeFixture.hasTyped())
  }

  // The limit of that: an address of which the file does not say what it is of is a variable's as well as a function's
  // (the relocations are the same), and has to be found, as on a device.
  @Test fun anAddressAloneMayBeAVariables() {
    ScopeFixture.load()
    ScopeFixture.loadLoose()
    assertTrue(ScopeFixture.hasShown())
  }

  // SoLoader (React Native) makes a File of ApplicationInfo.nativeLibraryDir (apksim left it null: a
  // NullPointerException in Application.onCreate) and names libraries with System.mapLibraryName (the host's
  // libNAME.dylib here before). A library found there loads by path, as SoLoader loads it.
  @Test fun nativeLibraryDirAndLibraryNamesAreAndroids() {
    assertEquals("libonloadchild.so", System.mapLibraryName("onloadchild"))
    val dir = InstrumentationRegistry.getInstrumentation().targetContext.applicationInfo.nativeLibraryDir
    assertTrue("nativeLibraryDir is null", dir != null)
    // A device leaves the folder empty when the APK keeps its libraries uncompressed (extractNativeLibs false).
    val lib = java.io.File(dir, System.mapLibraryName("onloadchild"))
    if (lib.isFile) {
      System.load(lib.path)
      assertEquals(false, OnLoadFixture.probeInitialized)
      assertEquals(42, OnLoadFixture.childValue())
    }
  }

  // Only with `-e nativeStackOverflow java` or `native` (scripts/native-overflow-check.sh): native code that overflows
  // its stack, on a Java thread or on one the library started, ends the process, as on a device, and apksim must say so
  // ("native crash: stack overflow") rather than vanish with SIGILL (issue 876). Skipped otherwise: it ends the run.
  @Test fun nativeStackOverflowIsReported() {
    val where = InstrumentationRegistry.getArguments().getString("nativeStackOverflow")
    assumeTrue(where == "java" || where == "native")
    // Load the library here, so the worker's alternate stack can only come from the native-entry trampoline
    // (jt_common), not from System.loadLibrary on the worker.
    LoaderFixture.toString()
    val worker = Thread { LoaderFixture.overflowStack(where == "native") }
    worker.start()
    worker.join()
  }

  @Test fun nativeEntryRebuildsStackArguments() {
    assertEquals(-41, LoaderFixture.stackArgs(1, 2, 3, 4, 5, 6, -7, 8))
  }

  // A large social app's HTTP client has a native method of 75 arguments.
  @Test fun nativeEntryTakesAsManyArgumentsAsTheMethodHas() {
    assertEquals(0, LoaderFixture.manyStackArgs(
      false, 0, -300, 0L shl 33, 0, 0.25f, 0.5, true, -1, -301, 1L shl 33, -1, 1.25f, 1.5, false, -2, -302, 2L shl 33, -2,
      2.25f, 2.5, true, -3, -303, 3L shl 33, -3, 3.25f, 3.5, false, -4, -304, 4L shl 33, -4, 4.25f, 4.5, true, -5, -305,
      5L shl 33, -5, 5.25f, 5.5, false, -6, -306, 6L shl 33, -6, 6.25f, 6.5, true, -7, -307, 7L shl 33, -7, 7.25f, 7.5, false,
      -8, -308, 8L shl 33, -8, 8.25f, 8.5, true, -9, -309, 9L shl 33, -9, 9.25f, 9.5, false, -10, -310, 10L shl 33, -10,
      10.25f, 10.5, true, -11, -311, 11L shl 33, -11, 11.25f, 11.5, false, -12, -312, 12L shl 33, -12, 12.25f, 12.5, true, -13,
      -313, 13L shl 33, -13, 13.25f, 13.5, LoaderFixture,
    ))
  }

  /**
   * The loaders that have the app's classes: the Context's, which the app's classes say is theirs, and the one reflection
   * and native code are told of (the JVM's own here, the same one on a device).
   */
  private fun appLoaders(): Set<ClassLoader> = setOf(
    InstrumentationRegistry.getInstrumentation().targetContext.classLoader,
    LoaderFixture::class.java.classLoader!!,
    Class::class.java.getMethod("getClassLoader").invoke(LoaderFixture::class.java) as ClassLoader,
  ).also { if (Build.FINGERPRINT == "robolectric") assertEquals("$it", 2, it.size) }

  @Test fun tailCallFromNativeToClassLoader() {
    for (loader in appLoaders()) tailCallFromNativeToClassLoader(loader)
  }

  private fun tailCallFromNativeToClassLoader(loader: ClassLoader) {
    val app = LoaderFixture::class.java
    assertEquals(app, LoaderFixture.load(loader, app.name))
    assertThrows(ClassNotFoundException::class.java) { LoaderFixture.load(loader, "missing.NoSuchClass") }
    val custom = object : ClassLoader(loader) {
      override fun loadClass(name: String, resolve: Boolean): Class<*> =
        if (name == "my/alias") app else super.loadClass(name, resolve)
    }
    assertEquals(app, LoaderFixture.load(custom, "my/alias"))
    assertEquals(app, LoaderFixture.loadA(custom, "my/alias"))
    assertEquals(String::class.java, LoaderFixture.loadA(loader, "java/lang/String"))
    assertEquals(app, LoaderFixture.loadA(loader, app.name.replace('.', '/')))
    assertEquals(String::class.java, LoaderFixture.load(loader, "java/lang/String"))
    assertEquals(ByteArray::class.java, LoaderFixture.load(loader, "[B"))
    assertEquals(Array<String>::class.java, LoaderFixture.load(loader, "[Ljava/lang/String;"))
  }

  // Chromium's JNI (the embedded Cronet too) looks its classes up by JNI name in a ClassLoader of its own whose parent is
  // the app's, and the JDK's refuses such a name with NoClassDefFoundError, which ended the process (issue 1067). ART
  // takes it at every step: an own loader's overrides and its findClass see the name as it was asked for.
  @Test fun ownLoadersFindClassesByJniName() {
    val app = LoaderFixture::class.java
    val context = InstrumentationRegistry.getInstrumentation().targetContext.classLoader
    val missing = "missing/NoSuchClass"
    for ((how, load) in loads()) {
      for (root in appLoaders()) {
        val asked = mutableListOf<String>()
        val loaders = listOf(
          Finds(root, asked),
          object : Finds(root, asked) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> = super.loadClass(name, resolve)
          },
          object : Finds(root, asked) {
            override fun loadClass(name: String): Class<*> = super.loadClass(name)
          },
          Finds(Finds(root, mutableListOf()), asked),
        )
        for ((i, loader) in loaders.withIndex()) {
          val at = "$how, loader $i of $root"
          assertEquals(at, app, load(loader, app.name.replace('.', '/')))
          assertEquals(at, String::class.java, load(loader, "java/lang/String"))
          assertEquals(at, android.app.Activity::class.java, load(loader, "android/app/Activity"))
          assertEquals(at, IntArray::class.java, load(loader, "[I"))
          assertEquals(at, Array<String>::class.java, load(loader, "[Ljava/lang/String;"))
          assertEquals("$at: found by its parent", emptyList<String>(), asked)
          assertThrows(at, ClassNotFoundException::class.java) { load(loader, missing) }
          assertEquals(at, listOf(missing), asked)
          asked.clear()
          assertEquals(at, app, load(loader, app.name))
        }
      }
      // What only its findClass finds (JNIUtils.JniClassLoader's delegate).
      val delegating = object : ClassLoader(ClassLoader.getSystemClassLoader()) {
        override fun findClass(name: String): Class<*> = context.loadClass(name)
      }
      assertEquals(how, app, load(delegating, app.name.replace('.', '/')))
      for (root in appLoaders()) {
        assertEquals("$how, $root", app, load(root, app.name.replace('.', '/')))
        assertThrows("$how, $root", ClassNotFoundException::class.java) { load(root, missing) }
      }
    }
  }

  // An SDK's native code finds its classes with the app loader's findClass and JNI names. ART's answers a class of the
  // app's files, loaded already or not; the JDK's refused the slashes with NoClassDefFoundError.
  @Test fun findClassFromNativeTakesJniNames() {
    val app = LoaderFixture::class.java
    val name = app.name.replace('.', '/')
    for (base in listOf(false, true)) {
      for (loader in appLoaders()) {
        val at = "$loader, base $base"
        assertEquals(at, app, LoaderFixture.find(loader, name, base))
        assertThrows(at, ClassNotFoundException::class.java) { LoaderFixture.find(loader, "missing/NoSuchClass", base) }
        assertThrows(at, ClassNotFoundException::class.java) { LoaderFixture.find(loader, "java/lang/String", base) }
        assertThrows(at, ClassNotFoundException::class.java) { LoaderFixture.find(loader, "[I", base) }
      }
      val asked = mutableListOf<String>()
      val own = Finds(app.classLoader!!, asked)
      assertThrows(ClassNotFoundException::class.java) { LoaderFixture.find(own, name, base) }
      assertEquals("the name as it came, and no parent asked", listOf(name), asked)
      // The platform's loader with no files has no class, whatever its parent has.
      val empty = java.net.URLClassLoader(arrayOf(), app.classLoader)
      assertThrows(ClassNotFoundException::class.java) { LoaderFixture.find(empty, name, base) }
    }
  }

  /** Every way to `loadClass` there is a hook for: from Java, by reflection and through the JNI functions (issue 1097). */
  private fun loads(): Map<String, (ClassLoader, String) -> Class<*>> = buildMap {
    put("CallObjectMethod", LoaderFixture::load)
    put("CallObjectMethodA", LoaderFixture::loadA)
    put("Java") { l, n -> l.loadClass(n) }
    put("ClassLoader's Method") { l, n -> reflected(ClassLoader::class.java.getMethod("loadClass", String::class.java), l, n) }
    put("the loader's Method") { l, n -> reflected(l.javaClass.getMethod("loadClass", String::class.java), l, n) }
    put("the protected Method") { l, n -> reflected(protectedLoad().apply { isAccessible = true }, l, n, false) }
    for (virtual in listOf(true, false)) for (resolve in listOf(true, false)) for (form in 0..(if (virtual) 5 else 2)) {
      put("loadBy virtual $virtual, resolve $resolve, form $form") { l, n -> LoaderFixture.loadBy(l, n, virtual, resolve, form) }
    }
  }

  private fun protectedLoad() =
    ClassLoader::class.java.getDeclaredMethod("loadClass", String::class.java, Boolean::class.javaPrimitiveType)

  private fun reflected(m: Method, loader: ClassLoader, vararg args: Any?): Class<*> =
    try {
      m.invoke(loader, *args) as Class<*>
    } catch (e: InvocationTargetException) {
      throw e.targetException
    }

  // What tells the JNI calls apart: a call that is not virtual runs ClassLoader's own method, not the loader's override.
  @Test fun nonvirtualLoadClassSkipsTheLoadersOverride() {
    val app = LoaderFixture::class.java
    val custom = object : ClassLoader(app.classLoader) {
      override fun loadClass(name: String): Class<*> = if (name == "my/public") app else super.loadClass(name)
      override fun loadClass(name: String, resolve: Boolean): Class<*> =
        if (name == "my/protected") app else super.loadClass(name, resolve)
    }
    for (form in 0..2) {
      assertEquals(app, LoaderFixture.loadBy(custom, "my/public", virtual = true, resolve = false, form))
      assertEquals(app, LoaderFixture.loadBy(custom, "my/protected", virtual = true, resolve = true, form))
      // ClassLoader.loadClass(String) calls loadClass(String, boolean), which is virtual again.
      assertEquals(app, LoaderFixture.loadBy(custom, "my/protected", virtual = false, resolve = false, form))
      for ((name, resolve) in listOf("my/public" to false, "my/public" to true, "my/protected" to true)) {
        assertThrows("$name, $form", ClassNotFoundException::class.java) {
          LoaderFixture.loadBy(custom, name, virtual = false, resolve = resolve, form)
        }
      }
    }
  }

  // ClassLoader.loadClass(String, boolean) does not read its second argument; a loader's override of it may.
  @Test fun loadClassKeepsResolveForAnOverride() {
    val app = LoaderFixture::class.java
    val asked = mutableListOf<Boolean>()
    val custom = object : ClassLoader(app.classLoader), Resolves {
      override fun loadClass(name: String, resolve: Boolean): Class<*> {
        asked += resolve
        return super<ClassLoader>.loadClass(name, resolve)
      }
    }
    val name = app.name.replace('.', '/')
    for (resolve in listOf(true, false)) {
      assertEquals(app, custom.loadClass(name, resolve))
      assertEquals(app, resolving(custom, name, resolve))
      assertEquals(app, reflected(protectedLoad().apply { isAccessible = true }, custom, name, resolve))
      assertEquals(List(3) { resolve }, asked)
      asked.clear()
      // The native calls of the protected method pass true; loadClass(name) comes to it with false.
      for (form in 0..5) assertEquals(app, LoaderFixture.loadBy(custom, name, virtual = true, resolve = resolve, form))
      assertEquals(List(6) { resolve }, asked)
      asked.clear()
    }
  }

  private interface Loads {
    fun loadClass(name: String): Class<*>
  }

  private interface Resolves {
    fun loadClass(name: String, resolve: Boolean): Class<*>
  }

  // The calls as DEX's invoke-interface.
  private fun loading(source: Loads, name: String) = source.loadClass(name)

  private fun resolving(source: Resolves, name: String, resolve: Boolean) = source.loadClass(name, resolve)

  // An interface of the app's may have ClassLoader's method, and a loader that inherits it is one of its implementations.
  @Test fun loadClassThroughAnInterfaceTakesJniNames() {
    val app = LoaderFixture::class.java
    val asked = mutableListOf<String>()
    val inherits = object : Finds(app.classLoader!!, asked), Loads {}
    val overrides = object : Finds(app.classLoader!!, asked), Loads {
      override fun loadClass(name: String): Class<*> = if (name == "my/alias") app else super<Finds>.loadClass(name)
    }
    for (loader in listOf<Loads>(inherits, overrides)) {
      for (name in listOf(app.name, app.name.replace('.', '/'))) assertEquals(app, loading(loader, name))
      assertEquals(IntArray::class.java, loading(loader, "[I"))
      assertThrows(ClassNotFoundException::class.java) { loading(loader, "missing/NoSuchClass") }
      assertEquals(listOf("missing/NoSuchClass"), asked)
      asked.clear()
    }
    assertEquals(app, loading(overrides, "my/alias"))
    // What is no class loader gets its own call, with the arguments as they were.
    val names = mutableListOf<String>()
    val other = object : Loads, Resolves {
      override fun loadClass(name: String): Class<*> = app.also { names += name }
      override fun loadClass(name: String, resolve: Boolean): Class<*> = app.also { names += "$name $resolve" }
    }
    assertEquals(app, loading(other, "a/b"))
    assertEquals(app, resolving(other, "a/b", true))
    assertEquals(app, resolving(other, "[I", false))
    assertEquals(listOf("a/b", "a/b true", "[I false"), names)
  }

  // A reflective call keeps what Method.invoke checks and how it reports, whatever the name.
  @Test fun reflectiveLoadClassKeepsMethodInvokesRules() {
    for (loader in appLoaders()) reflectiveLoadClassKeepsMethodInvokesRules(loader)
  }

  private fun reflectiveLoadClassKeepsMethodInvokesRules(loader: ClassLoader) {
    val load = ClassLoader::class.java.getMethod("loadClass", String::class.java)
    for (name in listOf("missing/NoSuchClass", "missing.NoSuchClass")) {
      val e = assertThrows(name, InvocationTargetException::class.java) { load.invoke(loader, name) }
      assertTrue("$name: ${e.targetException}", e.targetException is ClassNotFoundException)
      assertThrows(name, IllegalAccessException::class.java) { protectedLoad().invoke(loader, name, false) }
      assertThrows(name, IllegalArgumentException::class.java) { load.invoke(loader, name, false) }
      assertThrows(name, IllegalArgumentException::class.java) { load.invoke("not a loader", name) }
      assertThrows(name, NullPointerException::class.java) { load.invoke(null, name) }
    }
    assertThrows(IllegalArgumentException::class.java) { load.invoke(loader, 1) }
    assertThrows(IllegalArgumentException::class.java) { load.invoke(loader) }
    val args = arrayOf<Any?>("java/lang/String")
    assertEquals(String::class.java, load.invoke(loader, *args))
    assertEquals("java/lang/String", args[0])
  }

  /** Finds nothing its parent does not, and says what it was asked for. */
  private open class Finds(parent: ClassLoader, private val asked: MutableList<String>) : ClassLoader(parent) {
    override fun findClass(name: String): Class<*> {
      asked += name
      throw ClassNotFoundException(name)
    }
  }

  @Test fun relocatedStringsOnNativeThread() = assertEquals("ok", LoaderFixture.check("table"))

  @Test fun stackGuardIsStableOnEveryThread() = assertEquals("ok", LoaderFixture.check("stackGuard"))

  // A constructor may start a thread and wait for it, and that thread use the library's thread-local variables.
  @Test fun aConstructorsThreadHasThreadLocals() = assertEquals("ok", LoaderFixture.check("tls-in-constructor"))

  @Test fun threadLocalsArePerThreadAndKeepRegisters() = assertEquals("ok", LoaderFixture.check("tls"))

  @Test fun mutexesWorkAtFourModEight() = assertEquals("ok", LoaderFixture.check("mutex"))

  @Test fun conditionVariablesWorkAtFourModEight() = assertEquals("ok", LoaderFixture.check("cond"))

  @Test fun threadAttributesReachTheThread() = assertEquals("ok", LoaderFixture.check("threadAttr"))

  @Test fun barriersCanBeReusedAndDestroyedAtOnce() = assertEquals("ok", LoaderFixture.check("barrier"))

  // Unnamed semaphores at 4 mod 8 (issue 848: macOS's sem_init fails, so sem_wait returned at once): a wait that
  // blocks until another thread posts, counts, trywait, timed waits on both clocks, and a semaphore as a mutex.
  @Test fun semaphoresBlockUntilPostedAtFourModEight() = assertEquals("ok", LoaderFixture.check("sem"))

  @Test fun setjmpStaysInsideItsBuffer() = assertEquals("ok", LoaderFixture.check("setjmp"))

  // Between two stacks of its own, as a coroutine library does, to the one at the lower address.
  @Test fun longjmpReachesAnotherStack() = assertEquals("ok", LoaderFixture.check("setjmp-stacks"))

  // The library imports zlib from libz.so: on Linux the JVM keeps its zlib private, so the loader must find the host's (issue 148).
  @Test fun zlibRoundTripsThroughTheHostsLibz() = assertEquals("ok", LoaderFixture.check("zlib"))

  // timerfd: counts added up for a late reader, EAGAIN, disarm, EINVAL, 200 create/close cycles (issue 477).
  // The fixture reads twice in a row and wants nothing the second time; a 10 ms expiry that falls between the two reads
  // gives it one more count, on Linux too (macOS wakes sleeps and timers together, so about one run in 50).
  @Test fun timerfdCountsLikeLinux() {
    val between = "a second read at once gave 8 "
    val result = (1..3).firstNotNullOfOrNull { LoaderFixture.check("timerfd").takeUnless { it.startsWith(between) } }
    assertEquals("ok", result)
  }

  // setpriority on a thread of the process succeeds, as on a device (Flutter's engine logs a failure otherwise).
  @Test fun setpriorityOnOwnThreadsSucceeds() = assertEquals("ok", LoaderFixture.check("priority"))

  // Flutter's debug engine: Dart lets go of the pages of a snapshot it reads again later.
  @Test fun aLibrarysConstantsOutlastMadvise() = assertEquals("ok", LoaderFixture.check("dontNeed"))

  // An allocator that gives back part of a static arena counts on zeros there. macOS keeps what any such memory held.
  @Test fun aLibrarysUninitialisedDataIsZeroAfterMadvise() {
    assumeTrue(!mac)
    assertEquals("ok", LoaderFixture.check("dontNeedZeroes"))
  }

  // What Dart's event handler and Rust's mio need first (every Flutter app aborted at pipe2): pipe2's flags, eventfd's
  // counter, epoll level-triggered, edge-triggered and one-shot, and the API-26 system property calls.
  @Test fun pipe2TakesLinuxFlags() = assertEquals("ok", LoaderFixture.check("pipe2"))

  @Test fun eventfdCountsLikeLinux() = assertEquals("ok", LoaderFixture.check("eventfd"))

  @Test fun epollLevelEdgeAndOneShot() = assertEquals("ok", LoaderFixture.check("epoll"))

  // close(-1) and close(AT_FDCWD), which Flutter's file code does, are EBADF and write to no table.
  @Test fun closeOfANegativeDescriptorWritesNothing() = assertEquals("ok", LoaderFixture.check("closebadfd"))

  @Test fun systemPropertiesFindAndReadBack() = assertEquals("ok", LoaderFixture.check("properties"))

  // apksim's system property shims accept NULL names and prop_info handles without crashing.
  // Android itself crashes on NULL here, so run this check only under apksim.
  @Test fun systemPropertiesAcceptNullArguments() {
    assumeTrue(System.getProperties().stringPropertyNames().any { it.startsWith("apksim.") })
    assertEquals("ok", LoaderFixture.check("properties-null"))
  }

  // __openat_2, lseek64, malloc_usable_size: bionic names macOS lacks, which Dart's file code calls next.
  @Test fun bionicOnlyLibcNamesWork() = assertEquals("ok", LoaderFixture.check("libcNames"))

  // ioctl(FIOCLEX/FIONCLEX) with a stale pointer in the unused third argument (libuv's uv__cloexec): the shim read
  // through it and crashed (issue 829). FIONBIO, FIONREAD and an unhandled request's ENOTTY beside them.
  @Test fun ioctlCloexecIgnoresItsThirdArgument() = assertEquals("ok", LoaderFixture.check("ioctl"))

  // Bionic-only imports that were missing (issue 829): __fgets_chk, __fread_chk, __pread_chk, __pwrite_chk,
  // __readlink_chk, __strncpy_chk2, __get_h_errno, ATrace_beginSection/endSection.
  @Test fun bionicFortifyHErrnoAndATraceWork() = assertEquals(
    "ok",
    LoaderFixture.bionicExtras(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir.path),
  )

  // The fortified calls Cronet's libraries import (__pread64_chk, __pwrite64_chk) and the others of their kind, with
  // pthread_gettid_np where the system has it: unbound, the first call of one stopped the thread that made it.
  @Test fun fortifiedFileSocketAndPollCallsWork() = assertEquals(
    "ok",
    LoaderFixture.fortifiedIo(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir.path),
  )

  // funopen64: a stream of the app's own functions, whose offsets are 64-bit. glibc has no funopen to answer it with.
  @Test fun aStreamOfTheAppsOwnFunctionsWorks() {
    assumeTrue(mac || System.getProperties().stringPropertyNames().none { it.startsWith("apksim.") })
    assertEquals("ok", libc("cookieStream"))
  }

  // pthread_mutexattr_setpshared and its condition and read-write lock kin, which LMDB calls for its lock file.
  @Test fun processSharedAttributesAreKept() = assertEquals("ok", LoaderFixture.check("pshared"))

  // pthread_cleanup_push and pop call two functions of bionic's own; what is left runs when the thread exits.
  @Test fun threadCleanupFunctionsRun() = assertEquals("ok", LoaderFixture.check("cleanup"))

  // Bionic's structs, constants and variadic functions against the host's (libcfixture.c), each struct with guard bytes
  // after it: macOS's statfs, utsname, termios and mbstate_t are larger and overran the caller's, and its msync,
  // unlinkat, signal and rlimit numbers differ.
  private fun libc(name: String) =
    LoaderFixture.checkLibc(name, InstrumentationRegistry.getInstrumentation().targetContext.cacheDir.path)

  @Test fun unameIsLinux() = assertEquals("ok", libc("uname"))

  @Test fun statfsAndStatvfsStayInsideTheirStructs() = assertEquals("ok", libc("statfs"))

  @Test fun timevalsAndRusageAreLinuxs() = assertEquals("ok", libc("times"))

  @Test fun aSocketCallsFailureReachesErrnoReadThroughAnEarlierPointer() = assertEquals("ok", libc("socketErrno"))

  @Test fun tcgetattrStaysInsideTermios() = assertEquals("ok", libc("termios"))

  @Test fun sigaltstackReportsWhatWasSet() = assertEquals("ok", libc("sigaltstack"))

  @Test fun resourceLimitsHaveLinuxNumbers() = assertEquals("ok", libc("rlimits"))

  @Test fun multibyteConversionsStayInsideMbstate() = assertEquals("ok", libc("multibyte"))

  @Test fun fileFlagsAreLinuxs() = assertEquals("ok", libc("files"))

  @Test fun signalNumbersAreLinuxs() = assertEquals("ok", libc("signals"))

  @Test fun variadicFunctionsReadTheirArguments() = assertEquals("ok", libc("variadics"))

  @Test fun nativeCodeCallsAMethodOfAHundredArguments() = assertEquals("ok", libc("longCall"))
  // As many as the format has: a UUID parser's 17 (12 were passed on, and the rest was stored where the stack said).
  @Test fun scanfStoresThroughEveryPointer() = assertEquals("ok", libc("scans"))

  // On Linux printf's wide conversions are glibc's, by the process's locale ("C" in the image).
  @Test fun wideTextIsUtf8InFormats() {
    assumeTrue(mac)
    assertEquals("ok", libc("wideText"))
  }

  // dlopen of a library that does not exist is NULL with a dlerror, so an app's probe falls back as on a device.
  @Test fun dlopenFailsForALibraryThatIsNotThere() = assertEquals("ok", libc("dlopen"))

  // Libraries in a folder of the app's own find what they need and open beside them by DT_RUNPATH, and only by that.
  @Test fun aLibraryFindsOthersByItsRunpath() {
    val app = InstrumentationRegistry.getInstrumentation().targetContext
    val dir = File(app.filesDir, "runpath").apply { deleteRecursively(); resolve("more").mkdirs() }
    for (name in listOf("part", "none", "user", "late")) {
      val file = "librunpath$name.so"
      app.assets.open("runpath/${Build.SUPPORTED_ABIS[0]}/$file").use { from ->
        File(if (name == "late") dir.resolve("more") else dir, file).outputStream().use { from.copyTo(it) }
      }
    }
    val refused = assertThrows(UnsatisfiedLinkError::class.java) { RunpathFixture.load("$dir/librunpathnone.so") }
    assertTrue("$refused", "librunpathpart.so" in refused.message!!)
    RunpathFixture.load("$dir/librunpathuser.so")
    assertEquals(42, RunpathFixture.answer())
  }

  // Data that reads as instructions keeps its bytes, also in the segment of the code, whose stack guard still works.
  @Test fun dataBetweenCodeIsLeftAlone() {
    val words = (0..2).map { Integer.toHexString(CodeDataFixture.word(it)) }
    assertEquals(listOf("d53bd040", "d53bd053", "d53b0020"), words)
    assertEquals(63, CodeDataFixture.guarded(64))
  }

  // The linker reads no section headers, so a wrong one of data over the code does not make the code data. A Mac's own
  // thread register holds a small number, not an address.
  @Test fun codeUnderADataHeaderIsChanged() {
    val pointer = CodeDataFixture.threadPointer()
    assertTrue("0x${pointer.toString(16)}", pointer > 0xffffffffL)
  }

  // android_dlopen_ext with a descriptor, a library inside another file and a second copy, and libdl's __loader_* names.
  @Test fun dlopenExtLoadsAsAsked() {
    val app = InstrumentationRegistry.getInstrumentation().targetContext
    val library = java.util.zip.ZipFile(app.applicationInfo.sourceDir).use { apk ->
      apk.getInputStream(apk.getEntry("lib/${Build.SUPPORTED_ABIS[0]}/libonloadext.so")).readBytes()
    }
    val dir = File(app.cacheDir, "ext").apply { mkdirs() }
    File(dir, "libext.so").writeBytes(library)
    // Section headers said to be at 64, as after a tool changed the file: they are not where the library ends.
    java.nio.ByteBuffer.wrap(library).order(java.nio.ByteOrder.LITTLE_ENDIAN).putLong(40, 64).putShort(60, 0)
    File(dir, "holder").writeBytes(ByteArray(4096) { 1 } + library + ByteArray(5000) { 2 })
    assertEquals("ok", libc("dlopenExt"))
  }

  // System libraries apksim has nothing of (Vulkan, AAudio, NNAPI) are not there for a probe either.
  @Test fun dlopenOfASystemLibraryWithNoImplementationFails() {
    assumeTrue(mac)
    assertEquals("none", libc("unimplemented"))
  }

  // Imports nothing implements fail as the function does: NULL, 0, an error number (issue 897: glGetStringi's -1 crashed
  // the app in strlen).
  @Test fun missingImportsFailAsTheFunctionDoes() {
    val texture = SurfaceTexture(0)
    val surface = Surface(texture)
    assertEquals("ok", MissingFixture.check(surface))
    surface.release()
    texture.release()
  }

  // Names macOS, glibc or the JVM exports with another behaviour are missing imports, not bound (scripts/native-census.tsv).
  @Test fun aHostsOtherFunctionOfTheSameNameIsNotBound() {
    assumeTrue(!fallthrough && System.getProperties().stringPropertyNames().any { it.startsWith("apksim.") })
    assertEquals("refused", MissingFixture.refused())
  }

  // `--jvm -Dapksim.nativeFallthrough=true` (native-loader-check.sh), which binds them again. It goes with the switch.
  private val fallthrough = System.getProperty("apksim.nativeFallthrough") == "true"

  @Test fun theFallthroughSwitchBindsTheHostsFunctions() {
    assumeTrue(fallthrough)
    assertEquals("setitimer was bound (errno 0)", MissingFixture.refused())
  }

  // What every app process of a device has: ANDROID_ROOT, /proc/self/exe as a link to app_process, which is there (the
  // Dart VM reads the link as it starts, Swift's Foundation takes the program's folder for its main bundle: issue 1135), /system/etc/fonts.xml and the fonts under /system/fonts (Skia's Android font manager). Not in
  // the Linux image, whose /proc/self/exe is the JVM's.
  @Test fun aDevicesEnvironmentAndSystemFilesAreThere() {
    assumeTrue(mac || System.getProperties().stringPropertyNames().none { it.startsWith("apksim.") })
    assertEquals("ok", libc("deviceFiles"))
  }

  // scandir, alphasort and readdir_r were missing on the Mac, whose struct dirent is another: a font folder was empty.
  @Test fun foldersAreListedWithAndroidsEntries() = assertEquals("ok", libc("folderLists"))

  // __pread64_chk (a debug Flutter engine's), __sendto_chk and the like, and ppoll.
  @Test fun fortifiedCallsAreThere() =
    assertEquals("ok", FortifyFixture.check(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir.path))

  // What a Rust async runtime (tokio) sets up as it is built: epoll, its eventfd waker, the signal socket pair.
  @Test fun anAsyncRuntimesPollerAndWakersAreBuilt() = assertEquals("ok", libc("asyncRuntime"))

  // Rust's thread parking: the futex system call's FUTEX_WAIT_BITSET (a deadline on CLOCK_MONOTONIC) and its wake.
  @Test fun futexWaitsUntilADeadlineOrAWake() = assertEquals("ok", libc("futex"))

  // clock_nanosleep was a stub on the Mac that said ENOSYS at once: Rust's thread::sleep panics on that. renameat2 too.
  @Test fun clockNanosleepSleepsAndRenameat2Renames() = assertEquals("ok", libc("sleepAndRename"))

  // sysinfo, get_nprocs, mallinfo and __cfi_slowpath, which stubs answered: a device without memory or processors.
  @Test fun nativeCodeReadsTheDevicesMemoryAndTheHeaps() = assertEquals("ok", libc("memoryCalls"))

  // Three more names bionic has for a function that was there: missing on the Mac.
  @Test fun preadv64AndPwritev64TakeA64BitOffset() = assertEquals("ok", libc("vectors64"))

  @Test fun epollPwait64Waits() {
    assumeTrue(mac || System.getProperties().stringPropertyNames().none { it.startsWith("apksim.") })  // not on Linux
    assertEquals("ok", libc("epollPwait64"))
  }

  // Swift's libdispatch: the futex system call's locks that name their owner (issue 1166), as Linux's kernel has them:
  // the word's bits and the errors, deadlines and a lock handed on, and many threads at a few locks (futexfixture.c).
  @Test fun piFutexesKeepTheirOwnerInTheWord() = assertEquals("ok", libc("piFutex"))

  @Test fun aPiFutexIsHandedToTheThreadThatWaits() = assertEquals("ok", libc("piFutexOwner"))

  @Test fun contendedPiFutexesLetOneThreadIn() = assertEquals("ok", libc("piFutexContended"))

  // Realm sets room aside for its file (issue 1179); as an import nothing implemented, it threw as the database opened.
  @Test fun roomIsSetAsideForAFile() = assertEquals("ok", libc("room"))

  // The same numbers, structs and types as bionic's where the host's differ: error numbers, long double, rounding
  // modes, regex_t, passwd, pathconf, sendfile, getnameinfo, the __sF streams (hostfixture.c).
  @Test fun numbersAndLongDoublesAreAndroids() = assertEquals("ok", libc("numbers"))

  // Strict IEEE-754 binary128 exception flags and sub-half-ULP directed rounding for sqrtl (macOS shim and Linux glibc;
  // bionic's compiler-rt soft-fp helpers leave FE_INVALID clear and ignore FE_TOWARDZERO in __divtf3).
  @Test fun sqrtlRaisesInvalidAndRoundsStrictIeee() {
    assumeTrue(System.getProperties().stringPropertyNames().any { it.startsWith("apksim.") })
    assertEquals("ok", libc("sqrtlIeee"))
  }

  // Every long double function of the NDK, whose 128 bits no function of macOS takes (quadfixture.c): their answers were
  // 0, and printf's %Lf wrote half of the number.
  @Test fun longDoubleFunctionsHaveAll128Bits() = quad("functions")

  @Test fun theFloatingPointEnvironmentIsAndroids() = quad("environment")

  @Test fun longDoublesAreReadAndPrintedExactly() = quad("texts")

  private fun quad(part: String) {
    assumeTrue(mac || System.getProperties().stringPropertyNames().none { it.startsWith("apksim.") })
    assertEquals("ok", QuadFixture.check(part))
  }

  @Test fun textAndPathFunctionsAreAndroids() = assertEquals("ok", libc("text"))

  // Byte and wide character classes, order, dates and nl_langinfo: the "C" locale with UTF-8, whatever the host's is.
  @Test fun localeFunctionsAreAndroids() = assertEquals("ok", libc("locale"))

  // glob_t and the GLOB_ numbers, popen's "e", hdestroy, zlib's CRC table, groups.
  @Test fun globAndOtherHostFunctionsAreAndroids() = assertEquals("ok", libc("glob"))

  // ptrace(PTRACE_TRACEME) as anti-debugging code calls it: on Linux the launcher became the JVM's tracer, and the next
  // signal stopped the process for good. Not on a device, where zygote would become it.
  @Test fun aLibraryThatTracesItselfIsNotTraced() {
    assumeTrue(System.getProperties().stringPropertyNames().any { it.startsWith("apksim.") })
    assertEquals("ok", libc("traceme"))
  }

  // /proc/self/stat and status, read as crash reporters do (a Mac has no /proc): Java's opens are ProcFilesTest's.
  @Test fun aLibraryReadsItsOwnProcessInProc() = assertEquals("ok", libc("proc"))

  // /proc/self/limits, fd and task (issue 1095): the limits getrlimit gives, a descriptor's number as a path that can be
  // listed, read and opened again, and the threads by the numbers gettid gives.
  @Test fun aLibraryReadsItsLimitsOpenFilesAndThreadsInProc() = assertEquals("ok", libc("procLists"))

  // Its own code and data in /proc/self/maps and smaps (issue 1095), and memory that comes and goes meanwhile. In the Linux
  // image the list is the kernel's, for which a library is the loader's anonymous memory.
  @Test fun aLibraryFindsItsMemoryInProc() {
    assumeTrue(maps)
    val apksim = System.getProperties().stringPropertyNames().any { it.startsWith("apksim.") }
    // With extractNativeLibs=false a device maps the APK itself. Still check the addresses and all the file operations.
    val dir = InstrumentationRegistry.getInstrumentation().targetContext.applicationInfo.nativeLibraryDir
    val named = mac || (!apksim && java.io.File(dir, "libloaderfixture.so").isFile)
    assertEquals("ok", libc(if (mac) "procMapsMac" else if (named) "procMapsNamed" else "procMaps"))
  }

  // A thread that native code named from another, which macOS cannot do itself, and that Java's setName then names.
  @Test fun aThreadHasTheNameItWasGivenLast() {
    var said = ""
    kotlin.concurrent.thread { said = libc("javaNames") }.join()
    assertEquals("ok", said)
  }

  @Test fun filesAndSocketsTransferAsOnAndroid() = assertEquals("ok", libc("transfers"))

  // QUIC libraries import both; macOS has neither (issue 1058).
  @Test fun recvmmsgAndSendmmsgTakeSeveralDatagrams() = assertEquals("ok", libc("messages"))

  // OpenSSL's RAND_poll polls /dev/urandom before reading entropy; macOS's poll otherwise answers POLLNVAL on character devices.
  @Test fun characterDevicesPollAsOnLinux() = assertEquals("ok", libc("charDevices"))

  // AF_UNIX SCM_RIGHTS descriptor passing over sendmsg/recvmsg, MSG_CMSG_CLOEXEC, MSG_PEEK safety, and MSG_CTRUNC cleanup.
  @Test fun unixRightsTransferDescriptors() = assertEquals("ok", libc("unixRights"))

  // Chromium's async resolver uses libandroid.so's android_res_nquery/nsend/nresult/cancel and android_getaddrinfofornetwork.
  @Test fun multinetworkDnsQueriesResolveThroughLibandroid() {
    assumeTrue(mac || System.getProperties().stringPropertyNames().none { it.startsWith("apksim.") })
    assertEquals("ok", libc("multinetworkDns"))
  }

  @Test fun extendedAttributesAreLinuxs() = assertEquals("ok", libc("attributes"))

  // FrameworkNativesTest has Java's. On Linux the kernel's own calls answer native code, and tell of the mark.
  @Test fun apksimsMarkOnAPushedFileIsNotTheApps() {
    assumeTrue(mac)
    val file = java.io.File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "pushed").apply { createNewFile() }
    val host = java.nio.file.Files.getFileAttributeView(file.toPath(), java.nio.file.attribute.UserDefinedFileAttributeView::class.java)
    host.write("apksim.pushed", java.nio.ByteBuffer.wrap(byteArrayOf(1)))
    assertEquals("ok", libc("pushed"))
    assertEquals(listOf("apksim.pushed"), host.list())
    file.delete()
  }

  // What cpuinfo (ONNX Runtime, XNNPACK, PyTorch) reads as its library loads, and gives up without: the processors'
  // lists in /sys and /proc/cpuinfo, through open, stdio, opendir and system calls (processorfixture.c; issue 1045).
  @Test fun theProcessorsFilesAreThere() = assertEquals("ok", libc("processors"))

  // Those and the others of /proc and /sys that a device has for any app, so that the next one missing shows here.
  @Test fun theKernelsFilesAreThere() =
    assertEquals(if (maps) "ok" else "missing or empty: /proc/self/maps", libc("kernelFiles"))

  // The same files for Java code, saying the number of processors the runtime does. Linux's own files may list more
  // than a container or a cpuset gives the process, and so do a Mac's with -XX:ActiveProcessorCount.
  @Test fun javaReadsTheSameProcessors() {
    val n = Runtime.getRuntime().availableProcessors()
    val dir = File("/sys/devices/system/cpu")
    val folders = dir.listFiles { f -> f.name.matches(Regex("cpu[0-9]+")) }.orEmpty().size
    val blocks = File("/proc/cpuinfo").readLines().count { it.startsWith("processor\t") }
    assertTrue("$folders folders, $blocks blocks, $n processors", folders >= n && blocks >= n)
    assertEquals("/sys/devices/system/cpu/online", File(dir, "online").canonicalPath)
    if (!mac) return
    assertEquals(n, blocks)
    fun list(count: Int) = if (count > 1) "0-${count - 1}" else "0"
    val expected = mapOf("possible" to list(folders), "present" to list(folders), "online" to list(n))
    for ((name, list) in expected) assertEquals(name, list, File(dir, name).readText().trim())
  }

  // An app may read them and no more. On a Mac they are files of the instance's own, where all of this once worked but writing.
  @Test fun theProcessorsFilesCannotBeChanged() {
    val dir = File("/sys/devices/system/cpu")
    val online = File(dir, "online")
    val text = online.readText()
    val mine = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "online").also { it.delete() }
    assertFalse(online.delete() || online.renameTo(mine) || File(dir, "apksim-probe").mkdir() || File(dir, "cpu0/topology").delete())
    assertThrows(IOException::class.java) { File(dir, "apksim-probe").createNewFile() }
    if (mac) {  // the Linux image's user may be root
      assertThrows(IOException::class.java) { online.writeText("0") }
      assertFalse(online.setWritable(true) || online.canWrite() || dir.canWrite())
    }
    assertEquals(text, online.readText())
    java.nio.file.Files.copy(online.toPath(), mine.toPath())
    assertEquals(text, mine.readText())
    mine.delete()
  }

  // process_vm_readv and rt_sigprocmask as libunwind and Abseil use them, to ask whether an address can be read.
  @Test fun aLibraryCanAskWhetherAnAddressIsReadable() = assertEquals("ok", libc("ownMemory"))

  // nftw's struct stat (macOS) and FTW_ numbers (glibc).
  @Test fun nftwAndFtwWalkAsAndroids() = assertEquals("ok", libc("walk"))

  // <fts.h> (issue 1135): FTS, FTSENT and the stat in it have a layout of bionic's own.
  @Test fun ftsWalksAsAndroids() = assertEquals("ok", libc("fts"))

  // As Swift's Foundation lists the certificates: the entries are at the device's paths, and can be opened there.
  @Test fun ftsListsAFolderOfTheDevice() = assertEquals("ok", libc("ftsDevice"))

  // android/sharedmem.h (issue 1173): made, mapped twice, protected and closed in native code.
  @Test fun sharedMemoryIsAndroids() = assertEquals("ok", libc("sharedMemory"))

  // The same region in Java and in native code, whichever takes its protection away.
  @Test fun sharedMemoryGoesBetweenJavaAndNativeCode() {
    val (read, write) = OsConstants.PROT_READ to OsConstants.PROT_WRITE
    val memfd = !java.io.File("/dev/ashmem").exists()
    SharedMemory.create("java", 5000).use { memory ->
      val before = memory.mapReadWrite()
      before.put(0, 7)
      val fd = LoaderFixture.sharedFromJava(memory)
      assertTrue("dupFromJava is $fd", fd >= 0 && fd != LoaderFixture.sharedFromJava(memory).also { FdFixture.close(it) })
      assertEquals(5000, LoaderFixture.sharedSize(fd))
      if (memfd) assertEquals(0x06, LoaderFixture.sharedSeals(fd))
      assertEquals("the byte Java wrote", 7, LoaderFixture.sharedByte(fd, 8))
      assertEquals("the byte native code wrote", 8.toByte(), before[0])
      assertTrue(memory.setProtect(read))
      if (memfd) assertEquals(0x16, LoaderFixture.sharedSeals(fd))
      assertEquals("a native map to write", -OsConstants.EPERM, LoaderFixture.sharedByte(fd, 9))
      before.put(0, 10)
      assertEquals(10, LoaderFixture.sharedByte(fd, 0))
      assertEquals(OsConstants.EINVAL, LoaderFixture.sharedProtect(fd, read or write))
      FdFixture.close(fd)
      SharedMemory.unmap(before)
    }
    val memory = SharedMemory.create("native", 1)
    val fd = LoaderFixture.sharedFromJava(memory)
    assertEquals(0, LoaderFixture.sharedProtect(fd, read))
    if (memfd) assertEquals(0x16, LoaderFixture.sharedSeals(fd))
    val refused = assertThrows(ErrnoException::class.java) { memory.mapReadWrite() }
    assertEquals(OsConstants.EPERM, refused.errno)
    assertFalse("protection given back", memory.setProtect(read or write))
    assertEquals(0.toByte(), memory.mapReadOnly()[0])
    memory.close()
    assertEquals("a duplicate outlives the memory", 1, LoaderFixture.sharedSize(fd))
    FdFixture.close(fd)
    assertEquals("a closed SharedMemory", -1, LoaderFixture.sharedFromJava(memory))
    assertEquals("null", -1, LoaderFixture.sharedFromJava(null))
    ParcelFileDescriptor.createPipe().forEach {
      assertEquals("another class with a getFd", -1, LoaderFixture.sharedFromJava(it))
      it.close()
    }
  }

  // A region native code made has no name on the disk, only descriptors (issues 1171 and 1173).
  @Test fun aNativeRegionIsASharedMemory() {
    val fd = LoaderFixture.sharedCreate(5000)
    assertEquals(0, LoaderFixture.sharedByte(fd, 7))
    val memfd = !java.io.File("/dev/ashmem").exists()
    SharedMemory.fromFileDescriptor(ParcelFileDescriptor.adoptFd(fd)).use { memory ->
      assertEquals(5000, memory.size)
      val dup = SharedMemory::class.java.getMethod("getFdDup").invoke(memory) as ParcelFileDescriptor
      dup.use {
        if (memfd) assertEquals(0x06, android.system.Os.fcntlInt(it.fileDescriptor, 1034 /* F_GET_SEALS */, 0))
      }
      val map = memory.mapReadWrite()
      assertEquals(7.toByte(), map[0])
      SharedMemory.unmap(map)
      assertTrue(memory.setProtect(OsConstants.PROT_READ))
      assertEquals(OsConstants.EPERM, assertThrows(ErrnoException::class.java) { memory.mapReadWrite() }.errno)
      val copy = LoaderFixture.sharedFromJava(memory)
      if (memfd) assertEquals(0x16, LoaderFixture.sharedSeals(copy))
      assertEquals("a native map to write", -OsConstants.EPERM, LoaderFixture.sharedByte(copy, 9))
      FdFixture.close(copy)
    }
  }

  // pthread_cleanup_push and pop are functions in Android's libc, whose handlers its pthread_exit runs.
  @Test fun aThreadRunsWhatItPushedAsItEnds() = assertEquals("ok", libc("threadEnd"))

  @Test fun anotherThreadsNumberIsItsGettid() = assertEquals("ok", libc("threadNumber"))

  // mkstemp64, mkstemps64, mknod, mknodat and mkfifoat, as an archive's reader calls them.
  @Test fun newFilesAndFifosAreMade() = assertEquals("ok", libc("newFiles"))

  // alarm in a process native code forked, whose signal is to end that one.
  @Test fun aForkedProcessEndsAtItsAlarm() = assertEquals("ok", libc("childAlarm"))

  // pthread_getcpuclockid and clock_getcpuclockid, and the numbers Linux gives those clocks.
  @Test fun aThreadsCpuClockCanBeRead() = assertEquals("ok", libc("cpuClocks"))

  // Signal masks, and signals a thread blocks, sends to itself and takes (issue 1174): the shim's own, not the host's.
  // Before, a blocked signal ended the process.
  @Test fun signalMasksAreKeptByThread() = assertEquals("ok", libc("signalMasks"))

  @Test fun aBlockedSignalWaitsUntilItIsTaken() = assertEquals("ok", libc("signalQueue"))

  @Test fun signalfdReadsBlockedSignals() = assertEquals("ok", libc("signalfd"))

  // Not on a Mac, where a fork gives the memory of a library that is written to after it another object of the kernel's,
  // and /proc/self/maps then has no name for it: aLibraryFindsItsMemoryInProc fails in the same process.
  @Test fun aForkedChildHasNoSignalsOfItsParents() {
    assumeTrue(!mac)
    assertEquals("ok", libc("forkedSignals"))
  }

  // On a device the process's other threads block none of these, and one of them would take the signal.
  @Test fun aSignalToTheProcessWaitsForItsSender() {
    assumeTrue(System.getProperties().stringPropertyNames().any { it.startsWith("apksim.") })
    assertEquals("ok", libc("processSignals"))
  }

  // A thread whose library has blocked everything still runs Java: the JVM's own signals (a null pointer is a SIGSEGV
  // it catches, a thread is asked for its stack) are not what the library blocked.
  @Test fun javaRunsOnAThreadThatBlocksEverySignal() {
    assertEquals("ok", libc("blockAll"))
    try {
      val nothing: java.util.concurrent.atomic.AtomicReference<Collection<String>?> = java.util.concurrent.atomic.AtomicReference(null)
      repeat(20_000) {
        try {
          java.util.ArrayList(nothing.get())
          throw AssertionError("a list of null")
        } catch (e: NullPointerException) {
          // expected
        }
      }
      Runtime.getRuntime().gc()
      val me = Thread.currentThread()
      var stack: Array<StackTraceElement>? = null
      Thread { stack = me.stackTrace }.apply { start(); join() }
      assertTrue("no stack of this thread", stack!!.any { it.methodName == "javaRunsOnAThreadThatBlocksEverySignal" })
    } finally {
      assertEquals("ok", libc("unblockAll"))
    }
  }

  // Overloaded natives bound by their long JNI names, one naming a nested class (LoaderFixture$Callback, spelled
  // _00024 in the symbol): the binder compared against an unescaped '$' and left it unbound (issue 813).
  @Test fun overloadedNativesWithANestedClassInTheSignatureAreBound() {
    assertEquals("null callback", LoaderFixture.overloaded(null as LoaderFixture.Callback?))
    assertEquals("callback", LoaderFixture.overloaded(object : LoaderFixture.Callback {}))
    assertEquals("int 7", LoaderFixture.overloaded(7))
  }

  // JNI IsAssignableFrom(clazz1, clazz2) is "can clazz1 be cast to clazz2": (String, Object) true, (Object, String)
  // false, as on a device (issue 812 read the arguments the other way round).
  @Test fun isAssignableFromFollowsTheJniSpec() = assertEquals("ok", LoaderFixture.check("assignable"))

  // ART's NewStringUTF takes the four bytes standard UTF-8 has for an emoji, and its GetStringUTF* calls give them. HotSpot's
  // know modified UTF-8 only, and every emoji between an Expo module and JavaScript was lost (issue 1694).
  @Test fun jniTextHasFourByteCharacters() = assertEquals("ok", LoaderFixture.check("utf"))

  // As the last call of a native method, which leaves JNI no return address in the library.
  @Test fun jniTextInATailCallHasFourByteCharacters() {
    assertEquals("\uD83D\uDE00", LoaderFixture.emoji())
    assertEquals(6, LoaderFixture.utfLength("a\uD83D\uDE00z"))
  }

  // On a device CheckJNI, which a debuggable app has, ends the process here.
  @Test fun jniTextThatIsNoUtf8IsReadAsArtReadsIt() {
    assumeTrue(System.getProperties().stringPropertyNames().any { it.startsWith("apksim.") })
    assertEquals("ok", LoaderFixture.check("utfInvalid"))
  }

  // ART makes the message with NewStringUTF; HotSpot reads modified UTF-8 only here too (issue 1711).
  @Test fun thrownMessagesHaveFourByteCharacters() {
    assertEquals("ok", LoaderFixture.check("utfThrow"))
    val thrown = assertThrows(IllegalStateException::class.java) { LoaderFixture.throwEmoji(IllegalStateException::class.java) }
    assertEquals("\uD83D\uDE00", thrown.message)
  }

  // CheckJNI again.
  @Test fun thrownMessagesThatAreNoUtf8AreReadAsArtReadsThem() {
    assumeTrue(System.getProperties().stringPropertyNames().any { it.startsWith("apksim.") })
    assertEquals("ok", LoaderFixture.check("utfThrowInvalid"))
  }

  // The host's own libraries share the JNI table and keep modified UTF-8: the JDK's Class.forName hands the JVM a name so.
  @Test fun theHostsJniTextIsUnchanged() {
    LoaderFixture.emoji()  // the table is the app's from its first native library on
    val name = "dev.apksim.\uD83D\uDE00"
    val error = assertThrows(ClassNotFoundException::class.java) { Class.forName(name, false, String::class.java.classLoader) }
    assertTrue(error.message, error.message!!.replace('/', '.').contains(name))
  }

  // The APK's assets through AAssetManager_*/AAsset_*/AAssetDir_* (Flutter's engine reads flutter_assets so), on the
  // test's thread and on a native thread: lengths, buffer, read, seek, a folder's files, a stored asset's descriptor,
  // an asset with an emoji in its name.
  @Test fun assetsReadThroughLibandroid() =
    assertEquals("ok", LoaderFixture.assets(InstrumentationRegistry.getInstrumentation().targetContext.assets))

  // The NDK's ALooper on a native thread, run with pollOnce: a periodic timerfd, idents, a wake (issue 477).
  @Test fun aNativeThreadsLooperRunsATimerfdAndPipes() = assertEquals("ok", LoaderFixture.check("looperThread"))

  // A pipe added to the main thread's ALooper (forThread, no prepare: its Java Looper's) has its callback run on the
  // main thread while that Looper loops, once per write. The test body waits off the main looper's queue on a device
  // (the instrumentation thread) and here runs the main queue while it sleeps.
  @Test fun theMainThreadsLooperRunsFdCallbacksThere() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    var added = ""
    instrumentation.runOnMainSync { added = LoaderFixture.check("looperJavaAdd") }
    assertEquals("ok", added)
    try {
      assertEquals("ok", LoaderFixture.check("looperJavaWrite"))
      awaitHits("1")
      assertEquals("ok", LoaderFixture.check("looperJavaWrite"))
      awaitHits("2")
    } finally {
      var removed = ""
      instrumentation.runOnMainSync { removed = LoaderFixture.check("looperJavaRemove") }
      assertEquals("ok", removed)
    }
  }

  // A thread that calls ALooper_prepare and adds its fd first, and only then makes its Java Looper and loops on that, as
  // the message loop of an engine built on Flutter's fml does: on a device the Java Looper takes the thread's ALooper.
  @Test fun aJavaLooperMadeAfterTheNativeOneRunsItsFdCallbacks() {
    var added = ""
    var removed = ""
    var looper: Looper? = null
    val ready = java.util.concurrent.CountDownLatch(1)
    val thread = kotlin.concurrent.thread(name = "looper-after") {
      added = LoaderFixture.check("looperPrepareAdd")
      Looper.prepare()
      looper = Looper.myLooper()
      ready.countDown()
      if (added == "ok") {
        Looper.loop()
        removed = LoaderFixture.check("looperJavaRemove")
      }
    }
    assertTrue("the thread made no Looper", ready.await(5, java.util.concurrent.TimeUnit.SECONDS))
    assertEquals("ok", added)
    try {
      assertEquals("ok", LoaderFixture.check("looperJavaWrite"))
      awaitHits("1")
      assertEquals("ok", LoaderFixture.check("looperJavaWrite"))
      awaitHits("2")
    } finally {
      looper!!.quit()
      thread.join(5000)
    }
    assertEquals("ok", removed)
  }

  // The same on a HandlerThread's looper.
  @Test fun aHandlerThreadsLooperRunsFdCallbacksThere() {
    val thread = android.os.HandlerThread("looper-fixture").apply { start() }
    val handler = android.os.Handler(thread.looper)
    fun onThread(name: String): String {
      val latch = java.util.concurrent.CountDownLatch(1)
      var r = ""
      handler.post { r = LoaderFixture.check(name); latch.countDown() }
      assertTrue("$name never ran on the HandlerThread", latch.await(5, java.util.concurrent.TimeUnit.SECONDS))
      return r
    }
    try {
      assertEquals("ok", onThread("looperJavaAdd"))
      assertEquals("ok", LoaderFixture.check("looperJavaWrite"))
      awaitHits("1")
      assertEquals("ok", onThread("looperJavaRemove"))
    } finally {
      thread.quitSafely()
    }
  }

  // The NDK's AChoreographer, by dlsym as engines look for it: 20 frames in a row with increasing vsync times on
  // CLOCK_MONOTONIC, a delayed callback, a vsync callback with its timeline, the refresh rate. On a native thread's
  // looper, which no Java call was made on, and then on the main thread's and a HandlerThread's.
  @Test fun aNativeThreadsChoreographerRunsFrameCallbacks() {
    assertEquals("ok", LoaderFixture.check("choreographerThread"))
    val displays = InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(android.hardware.display.DisplayManager::class.java)
    val hz = displays.getDisplay(android.view.Display.DEFAULT_DISPLAY).refreshRate
    assertEquals("the refresh rate it was told", hz, 1_000_000f / LoaderFixture.check("choreographerPeriod").toInt(), 1f)
  }

  @Test fun theMainThreadsChoreographerRunsFrameCallbacks() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    choreographer { instrumentation.runOnMainSync(it) }
  }

  @Test fun aHandlerThreadsChoreographerRunsFrameCallbacks() {
    val thread = android.os.HandlerThread("choreographer-fixture").apply { start() }
    try {
      choreographer { android.os.Handler(thread.looper).post(it) }
    } finally {
      thread.quitSafely()
    }
  }

  private fun choreographer(run: (Runnable) -> Unit) {
    fun there(name: String): String {
      val latch = java.util.concurrent.CountDownLatch(1)
      var r = ""
      run { r = LoaderFixture.check(name); latch.countDown() }
      assertTrue("$name never ran", latch.await(5, java.util.concurrent.TimeUnit.SECONDS))
      return r
    }
    assertEquals("ok", there("choreographerStart"))
    val end = System.nanoTime() + 10_000_000_000L
    var result = LoaderFixture.check("choreographerResult")
    while (result.startsWith("waiting") && System.nanoTime() < end) {
      Thread.sleep(10)
      result = LoaderFixture.check("choreographerResult")
    }
    assertEquals("ok", there("choreographerStop"))
    assertEquals("ok", result)
  }

  private fun awaitHits(want: String) {
    val end = System.nanoTime() + 5_000_000_000L
    var hits = LoaderFixture.check("looperJavaHits")
    while (hits != want && System.nanoTime() < end) {
      Thread.sleep(10)
      hits = LoaderFixture.check("looperJavaHits")
    }
    assertEquals(want, hits)
  }

  // A library linked for 4 KB pages (an NDK before r27) whose code shares a page with RELRO: on macOS (16 KB pages,
  // never writable and executable at once) the page is read+execute once relocated, with or without
  // --move-shared-data. Relocated pointers in RELRO,
  // .data and .bss on pages of their own, an exported variable and calls through the PLT on the shared page all work.
  @Test fun codeSharingAPageWithRelroLoadsAndRuns() {
    PageFixtures.load4k()
    assertEquals("ok", PageFixtures.check4k())
    assertEquals("ok", PageFixtures.check4k())
    if (mac && maps) assertEquals("ok", libc("maps4k"))
  }

  // On the Mac the rest need writable data moved off a page it shares with code, which only --move-shared-data does
  // (apksim's property for it is visible here, as the test runs in apksim's process; `-e moveSharedData true` says the
  // same); by default such a library is refused (below). Elsewhere (Linux, a device) nothing moves and they always run.
  private val mac = System.getProperties().getProperty("os.name").orEmpty().startsWith("Mac")
  // A Mac has /proc/self/maps only for a launch with --proc-maps (ProcFilesTest.thereAreNoMadeUpMaps).
  private val maps get() = !mac || System.getProperty("apksim.procMaps") == "true"
  private val moving = System.getProperty("apksim.moveSharedData") == "true" ||
    InstrumentationRegistry.getArguments().getString("moveSharedData") == "true"

  private fun assumeLoadable() = assumeTrue(!mac || moving)

  // By default, on the Mac: a library whose writable data shares a page with code (-z norelro) is an
  // UnsatisfiedLinkError naming its APK entry, the rebuild and the switch, raised before it is registered, so the
  // app can catch it and every retry fails the same way.
  @Test fun writableDataSharingAPageWithCodeIsRefusedByDefault() {
    assumeTrue(mac && !moving)
    repeat(3) {
      val e = assertThrows(UnsatisfiedLinkError::class.java) { PageFixtures.loadNoRelro() }
      val message = e.message.orEmpty()
      assertTrue(message, message.contains("lib/arm64-v8a/libpagefixturenorelro.so is 4 KB aligned"))
      assertTrue(message, message.contains("max-page-size=16384"))
      assertTrue(message, message.contains("--move-shared-data"))
    }
  }

  // The same library with --move-shared-data: writable data (the table, .data, the GOT, .dynamic) moved to pages of
  // its own, the code (adrp, adr, a load literal) and relocations repointed at it.
  @Test fun writableDataSharingAPageWithCodeLoadsAndRuns() {
    assumeLoadable()
    PageFixtures.loadNoRelro()
    assertEquals("ok", PageFixtures.checkNoRelro())
    assertEquals("ok", PageFixtures.checkNoRelro())
    if (mac && maps) assertEquals("ok", libc("mapsMoved"))
  }

  // Moved data a C++ exception's unwinding needs (the personality slot .eh_frame reaches indirectly, and the typed
  // catches' type table): thrown three frames deep and caught by the right clause in the same library.
  @Test fun aCppExceptionIsCaughtWithItsPersonalitySlotMoved() {
    assumeLoadable()
    PageFixtures.loadCxx()
    assertEquals("ok", PageFixtures.checkCxx())
    assertEquals("ok", PageFixtures.checkCxx())
  }

  // With --move-shared-data on the Mac, moving libpagefixturefar.so's data puts it out of an adr's reach: every try
  // is an UnsatisfiedLinkError naming the APK entry that the app can catch (the failed load gives its address space
  // back). Elsewhere it loads and runs.
  @Test fun dataMovedOutOfReachIsALinkErrorEveryTime() {
    assumeLoadable()
    if (!mac) {
      PageFixtures.loadFar()
      assertEquals("ok", PageFixtures.checkFar())
      return
    }
    repeat(5) {
      val e = assertThrows(UnsatisfiedLinkError::class.java) { PageFixtures.loadFar() }
      val message = e.message.orEmpty()
      assertTrue(message, message.contains("lib/arm64-v8a/libpagefixturefar.so is 4 KB aligned"))
      assertTrue(message, message.contains("out of reach"))
    }
  }

  // --skip-library: the app's System.loadLibrary throws as for a library the APK lacks (run with
  // `--skip-library pagefixtureskipped -e skipLibrary true`; on a device the library does not exist at all).
  @Test fun aSkippedLibraryIsALinkErrorNamingItsEntry() {
    assumeTrue(InstrumentationRegistry.getArguments().getString("skipLibrary") == "true")
    val e = assertThrows(UnsatisfiedLinkError::class.java) { System.loadLibrary("pagefixtureskipped") }
    assertTrue(e.message, e.message.orEmpty().contains("lib/arm64-v8a/libpagefixtureskipped.so is skipped") ||
      e.message.orEmpty().contains("lib/x86_64/libpagefixtureskipped.so is skipped"))
  }

  // libcodefixture.so: a library that writes code at run time asks the processor for its cache lines to flush them
  // (compiler-rt's __clear_cache, in Dart's JIT and libffi). macOS ends the process at that instruction.
  @Test fun theCacheLineSizesCanBeRead() = assertEquals("ok", CodeFixture.check("cacheType"))

  @Test fun codeWrittenAgainRunsAsLastWritten() = assertEquals("ok", CodeFixture.check("rewrittenCode"))

  // A library that rounds to 16 KB pages and takes execute permission from the one it runs on is told EACCES on a Mac
  // (issue 1289): the return from mprotect was a SIGBUS. A helper that gives it back before it returns goes on working.
  @Test fun mprotectDoesNotStripExecuteFromActiveCodePages() {
    assumeTrue(mac)
    assertEquals("ok", CodeFixture.check("mprotectSelf"))
    raw("mprotectSelf")
  }

  // librawfixture.so: what Go's runtime does without the C library (WireGuard, gomobile). Before, its first write to the
  // thread block faulted (one read-only page stood for every thread's), and its own `svc` ended the process with SIGSYS.
  private fun raw(name: String) =
    assertEquals("ok", RawFixture.check(name, InstrumentationRegistry.getInstrumentation().targetContext.cacheDir.path))

  // macOS has neither function: Go's syscall package imports both.
  @Test fun setresuidAndSetresgidTakeOnlyTheAppsOwnIds() = raw("ids")

  // A goroutine's stack has a few hundred bytes left when it makes a call, and its code counts on every register.
  @Test fun aSystemCallKeepsRegistersAndTheStack() = raw("registers")

  @Test fun everyThreadHasItsOwnThreadSlot() = raw("threadSlot")

  @Test fun rawFutexesWaitAndWake() = raw("futex")

  // Takes 7 s: the shim reads a far deadline's clock again after 5 s, and must not end the wait there.
  @Test fun aRawFutexWaitGoesOnToAFarDeadline() = raw("futexFar")

  // Raw PI futexes with userspace fast-path acquisition must agree with raw gettid on the Android main thread.
  @Test fun rawPiFutexesAgreeWithMainThreadTid() {
    var said = ""
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
      said = RawFixture.check("piFutex", InstrumentationRegistry.getInstrumentation().targetContext.cacheDir.path)
    }
    assertEquals("ok", said)
  }

  // timer_create(SIGEV_THREAD_ID) (libc, syscall, and arm64 raw svc) and fcntl(F_SETOWN_EX) with F_OWNER_TID must
  // deliver signals to the Android main thread rather than the JVM's initial launcher thread.
  @Test fun timerCreateAndFcntlSetownExDeliverToMainThread() {
    assumeTrue(!mac)
    var said = ""
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
      said = RawFixture.check("timerTid", InstrumentationRegistry.getInstrumentation().targetContext.cacheDir.path)
    }
    assertEquals("ok", said)
  }

  // On arm64 Linux, a signal handler interrupting an intercepted raw syscall (such as a waiting raw PI futex) may
  // execute raw syscalls of its own without overwriting the outer call's saved registers or stack frame.
  @Test fun rawSyscallDispatcherIsReentrantAcrossSignals() {
    assumeTrue(!mac)
    var said = ""
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
      said = RawFixture.check("reentrant", InstrumentationRegistry.getInstrumentation().targetContext.cacheDir.path)
    }
    assertEquals("ok", said)
  }

  // Shared PI futexes (without FUTEX_PRIVATE_FLAG) must match across aliased MAP_SHARED mappings of the same backing object.
  @Test fun sharedPiFutexesMatchAcrossAliasedMappings() {
    assumeTrue(!mac)
    var said = ""
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
      said = LoaderFixture.checkLibc("piFutexShared", InstrumentationRegistry.getInstrumentation().targetContext.cacheDir.path)
    }
    assertEquals("ok", said)
  }

  // On the Android main thread, whose number is the process's for the app and another for Linux's kernel (issue 1625).
  private fun rawOnMain(name: String) {
    assumeTrue(!mac)
    var said = ""
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
      said = RawFixture.check(name, InstrumentationRegistry.getInstrumentation().targetContext.cacheDir.path)
    }
    assertEquals("ok", said)
  }

  // A crash reporter's child signals, reads and traces its parent's threads by the numbers the app has for them: it got
  // the JVM's first thread in the main thread's place.
  @Test fun aForkedChildReachesItsParentsMainThread() = rawOnMain("childAndParent")

  // A lock that names its owner in memory two processes share: the owner in the other one was taken for a thread that
  // had ended, and a child slept on after its parent had left the lock.
  @Test fun aPiFutexIsHeldAcrossProcesses() = rawOnMain("piProcesses")

  // FUTEX_WAIT_REQUEUE_PI and FUTEX_CMP_REQUEUE_PI, a condition variable's: the kernel wrote its own number of the thread.
  @Test fun aRequeuedWaiterHasThePiFutex() = rawOnMain("piRequeue")

  // Locks whose owner ends as others come or are moved to it: who waited, or came behind one that did, got ESRCH.
  @Test fun aPiFutexOutlivesItsOwners() = rawOnMain("piOwnersEnd")

  // /proc by syscall() and svc: the main thread's own link, EFAULT for a path or a place that is not there, and a handler
  // with little stack, whose call must not need more than the kernel's.
  @Test fun procCallsOfOnesOwnFindTheMainThread() = rawOnMain("procPaths")

  // ~tid << 3 | 6, the clock of a thread's CPU time, was the JVM's first thread's.
  @Test fun aThreadsCpuClockIsMadeFromItsNumber() = rawOnMain("threadClock")

  // A raw call by a handler on the alternate signal stack left that stack for the kernel to use again from its top.
  @Test fun aHandlersRawCallKeepsTheSignalStack() = rawOnMain("signalStack")

  @Test fun rawFileCallsAnswerAsTheKernel() = raw("files")

  // On Linux x86_64 raw `syscall` instructions are not rewritten, so on the Android main thread RAW(__NR_gettid)
  // sees the kernel's tid while gettid() reports pid; run on a worker thread there (as AndroidJUnitRunner does on a device).
  // App code here is told os.arch as ART says it ("x86_64", AppProperties), not HotSpot's "amd64".
  @Test fun rawCallsAnswerAsTheKernelNotTheCLibrary() {
    if (!mac && System.getProperty("os.arch") in listOf("amd64", "x86_64") && System.getProperties().stringPropertyNames().any { it.startsWith("apksim.") }) {
      var said = ""
      kotlin.concurrent.thread { said = RawFixture.check("kernel", InstrumentationRegistry.getInstrumentation().targetContext.cacheDir.path) }.join()
      assertEquals("ok", said)
    } else {
      raw("kernel")
    }
  }

  // Go recovers from a nil dereference by its SIGSEGV handler (fmt prints <nil> for one that way): it must run for a
  // fault in the library's own code, and only for that, as the JVM's implicit null checks are faults too. The Linux
  // image installs no handler set through the C library, and Go sets its own with a system call there.
  @Test fun aFaultInTheLibraryReachesItsHandlerAndNoOther() {
    assumeTrue(mac || System.getProperties().stringPropertyNames().none { it.startsWith("apksim.") })
    raw("fault")
    val none: Array<String?> = arrayOfNulls(1)
    repeat(20_000) { assertThrows(NullPointerException::class.java) { none[0]!!.length } }
    raw("rawFault")
    raw("fault")
  }

  @Test fun rawEpollAndEventfd() = raw("events")

  /** Chromium's network stack makes its timers with the system call itself, and ends the process when it gets none. */
  @Test fun rawTimerfd() = raw("timer")

  @Test fun rawSchedulingPolicies() = raw("policies")

  /** A crash reporter that could not name the page it had mapped gave it back, and had no memory to work with. */
  @Test fun prctlNamesMemory() = raw("memoryNames")

  /** clone, wait4, waitid and exit by the calls themselves: all four were ENOSYS on the Mac. */
  @Test fun rawChildrenAreMadeAndWaitedFor() = raw("children")

  /** popen of a library with bionic linked in crashed: its vfork writes to the thread it finds in the thread block. */
  @Test fun aLibrarysOwnVforkAndExecRunAProgram() = raw("ownPopen")

  @Test fun rawStatxInotifyAndOthers() = raw("moreCalls")

  // gomobile points 1 and 2 at a pipe whose reader logs: the app hung once the pipe was full.
  @Test fun loggingGoesOnWithStderrSentToAPipe() = raw("output")

  // Go's c-shared runtime installs an alternate signal stack, unblocks SIGPIPE via rt_sigprocmask, and requests
  // SA_ONSTACK through bionic's sigaction: HotSpot's SIGPIPE handler must not run on a 1 KB goroutine stack.
  @Test fun sigpipeUsesTheAlternateSignalStack() = raw("pipeStack")

  // libgofixture.so: the same two on x86_64, where Go's code is not rewritten. Before, Status crashed at its Go library's
  // first call, and then hung once the pipe was full.
  @Test fun goGetsAThreadSlotOfItsOwnOnX86() = assertEquals("ok", GoFixture.check("slot"))

  @Test fun loggingGoesOnWithGosPipeOverStderrOnX86() = assertEquals("ok", GoFixture.check("output"))

  // Before, an assertion or a FORTIFY check that ended the process said why into Go's pipe.
  @Test fun lastWordsAreNotLeftInGosPipeOnX86() = assertEquals("ok", GoFixture.check("lastWords"))

  // Reanimated imports Android's _Unwind_Resume. Before, it was a stub that returned, into code that is not there. Not
  // on arm64 yet. The last exception is let go by the next on its thread.
  @Test fun exceptionsPassThroughALibraryWithoutAnUnwinder() {
    val seen = UnwindFixture.exceptions()
    assertTrue(seen, seen == "arm64" || seen == "5050 300 0 1" || seen == "5050 300 0 0")
  }

  // The first exception is destroyed as the second one goes by, and has a third pass through the same function.
  @Test fun anExceptionsDestructorMayHaveOneOfItsOwn() {
    val seen = UnwindFixture.nested()
    assertTrue(seen, seen == "arm64" || seen == "1000 7 0")
  }
  // The rest of it, for a library that throws or walks the stack with it. Not on arm64 yet.
  @Test fun theUnwinderOfAndroidsLibcWalksAndCleansUp() {
    val seen = UnwindFixture.unwinder()
    assertTrue(seen, seen == "arm64" || seen == "walked, cleaned 12, raised 5")
    // And leaves those that are not its own alone: a thread that ends in C++ code, and a C++ exception through a C function.
    val others = UnwindFixture.others()
    assertTrue(others, others == "arm64" || others == "left 0, caught 42")
  }

  // The first call after a library was loaded takes a lock, which a handler that calls too must not find held by its own thread.
  @Test fun aSignalHandlerMayAskTheUnwinderWhileItLearnsOfALibrary() {
    val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    val dir = File(ctx.filesDir, "unwinder").apply { mkdirs() }
    val library = File(ctx.applicationInfo.nativeLibraryDir, "libunwindruntime.so")
    repeat(20) { library.copyTo(File(dir, "libcopy$it.so"), overwrite = true) }
    val seen = UnwindFixture.handler(dir.path)
    assertTrue(seen, seen == "arm64" || seen == "handled")
  }

  // Loaders walking BaseDexClassLoader's systemNativeLibraryDirectories / java.library.path find valid 64-bit ELF
  // placeholders for Android's NDK system libraries, and loading them resolves through the bionic shim.
  @Test fun systemLibrariesAreFoundOnClassLoaderPathAndLoadAsSystem() {
    val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    val loader = ctx.classLoader as dalvik.system.BaseDexClassLoader
    val zPath = loader.findLibrary("z")
    assertTrue("findLibrary(\"z\") was null", zPath != null)
    assertTrue("findLibrary(\"c\") was null", loader.findLibrary("c") != null)
    assertTrue("findLibrary(\"log\") was null", loader.findLibrary("log") != null)
    assertEquals(null, loader.findLibrary("nosuchlibrary"))
    val libPath = System.getProperty("java.library.path").orEmpty().split(File.pathSeparator)
    assertFalse("java.library.path should not include '.'", libPath.contains("."))
    assertTrue("placeholder dir should precede host library paths", zPath!!.startsWith(libPath.first() + File.separator))
    System.loadLibrary("z")
    System.load(zPath)
    val missing = File(ctx.filesDir, "missing-syslib-check/libz.so")
    assertThrows(UnsatisfiedLinkError::class.java) { System.load(missing.path) }
    val truncated = File(ctx.filesDir, "libz.so")
    try {
      truncated.writeText("not-an-elf")
      assertThrows(UnsatisfiedLinkError::class.java) { System.load(truncated.path) }
    } finally {
      truncated.delete()
    }
    assertEquals("ok", LoaderFixture.checkLibc("systemLibPath", zPath))
  }

  // ART writes a character outside the BMP as one 4-byte UTF-8 sequence and reads one back, so an app's native code can
  // hand an emoji to anything that takes UTF-8. A NUL is C0 80 and half a pair keeps its 3 bytes, as the JNI spec has them.
  @Test fun jniStringsAreUtf8OutsideTheBmp() {
    fun hex(bytes: ByteArray) = bytes.joinToString(" ") { "%02x".format(it) }
    for ((text, utf) in listOf(
      "x😀y" to "78 f0 9f 98 80 79",
      "😀😀" to "f0 9f 98 80 f0 9f 98 80",
      "é한\u0000a" to "c3 a9 ed 95 9c c0 80 61",
      "\ud83d-\ude00" to "ed a0 bd 2d ed b8 80",
      "plain" to "70 6c 61 69 6e",
      "" to "",
    )) {
      val length = utf.split(" ").count { it.isNotEmpty() }
      assertEquals(utf, hex(StringFixture.chars(text)))
      assertEquals(utf, length, StringFixture.length(text))
      // The buffer an app sizes with GetStringUTFLength holds it, and nothing past the NUL is written.
      assertEquals("$utf 00 55 55".trim(), hex(StringFixture.region(text, 0, text.length, length + 3)))
      assertEquals(utf, text, StringFixture.make(StringFixture.chars(text)))
    }
    assertEquals("a pair cut in two", "78 ed a0 bd 00", hex(StringFixture.region("x😀y", 0, 2, 5)))
    val long = "é😀".repeat(3000)
    assertEquals("counted across pieces", long.toByteArray().size, StringFixture.length(long))
    for (message in listOf("a😀b", "é😀😀 한", "plain")) {
      assertEquals(message, assertThrows(IllegalStateException::class.java) { StringFixture.raise(message) }.message)
    }
    assertEquals(hex(long.toByteArray()) + " 00 55", hex(StringFixture.region(long, 0, long.length, 6 * 3000 + 2)))
    assertEquals("a pair of 3 bytes each", "x😀", StringFixture.make(byteArrayOf(0x78, -0x13, -0x60, -0x43, -0x13, -0x48, -0x80)))
    assertThrows(StringIndexOutOfBoundsException::class.java) { StringFixture.region("x😀y", 2, 3, 1) }
    assertEquals("a method named outside the BMP", 7, StringFixture.`𐐷`())
  }

  // With a library loaded, apksim replaces the JNI table and only the app's libraries get ART's UTF-8 from it: the code
  // on the host's side of the app (the loader here, Android's own libraries) must still take text outside the BMP both
  // ways. A library's path and the loader's error are apksim's; a database's path is libandroid_runtime's.
  @Test fun hostCodeTakesPathsOutsideTheBmp() {
    StringFixture.chars("x")
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val copy = File(context.filesDir, "host-😀.so")
    File(context.applicationInfo.nativeLibraryDir, "libstringfixture.so").copyTo(copy, overwrite = true)
    System.load(copy.path)
    val bad = File(context.filesDir, "bad-😀.so").apply { writeText("not a library") }
    val error = assertThrows(UnsatisfiedLinkError::class.java) { System.load(bad.path) }
    assertTrue(error.message, "bad-😀.so" in error.message!!)
    copy.delete()
    bad.delete()
  }

  @Test fun databasePathsOutsideTheBmp() {
    StringFixture.chars("x")
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val file = File(context.filesDir, "host-😀.db")
    SQLiteDatabase.deleteDatabase(file)
    SQLiteDatabase.openOrCreateDatabase(file, null).use {
      it.execSQL("create table t(s text)")
      it.execSQL("insert into t values(?)", arrayOf<Any>("é😀"))
    }
    assertTrue("no ${file.name} in ${context.filesDir.list()?.toList()}", file.name in context.filesDir.list()!!)
    SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
      assertEquals(file.path, db.path)
      db.rawQuery("select s from t", null).use { assertTrue(it.moveToFirst()); assertEquals("é😀", it.getString(0)) }
    }
    SQLiteDatabase.deleteDatabase(file)
  }
}
