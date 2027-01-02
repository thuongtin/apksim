package dev.apksim.composeapp

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.SigningInfo
import android.content.pm.SigningInfoException
import android.content.pm.VersionedPackage
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A device installs no package without a signer, so apps read another package's signingInfo without a null check:
 * androidx's PackageInfoCompat.hasSignatures does, and a list of apps to look for with it often has a browser. Every
 * installed package names one, by each way to ask. All but [standInsDoNotClaimTheirNamesakesSigner] holds on an
 * emulator as well.
 */
@RunWith(AndroidJUnit4::class)
class InstalledPackageSignersTest {
  private val pm = InstrumentationRegistry.getInstrumentation().targetContext.packageManager
  private val modern = PackageManager.GET_SIGNING_CERTIFICATES
  @Suppress("DEPRECATION") private val legacy = PackageManager.GET_SIGNATURES

  private fun installed(name: String): Boolean =
    try { pm.getPackageInfo(name, 0); true } catch (e: PackageManager.NameNotFoundException) { false }

  @Suppress("DEPRECATION")
  private fun check(info: PackageInfo) {
    val name = info.packageName
    val signing = info.signingInfo
    assertNotNull("signingInfo of $name", signing)
    val signers = if (signing!!.hasMultipleSigners()) signing.apkContentsSigners else signing.signingCertificateHistory
    assertTrue("signers of $name", signers.isNotEmpty())
    assertTrue("signatures of $name", info.signatures!!.isNotEmpty())
    val der = signing.apkContentsSigners[0].toByteArray()
    val sha256 = MessageDigest.getInstance("SHA-256").digest(der)
    assertTrue(name, pm.hasSigningCertificate(name, sha256, PackageManager.CERT_INPUT_SHA256))
    assertTrue(name, pm.hasSigningCertificate(name, der, PackageManager.CERT_INPUT_RAW_X509))
    assertFalse(name, pm.hasSigningCertificate(name, ByteArray(32) { 0x5a }, PackageManager.CERT_INPUT_SHA256))
    val uid = pm.getPackageUid(name, 0)
    if (pm.getPackagesForUid(uid)?.contains(name) == true) {
      assertTrue("uid of $name", pm.hasSigningCertificate(uid, sha256, PackageManager.CERT_INPUT_SHA256))
      assertFalse("uid of $name", pm.hasSigningCertificate(uid, ByteArray(32) { 0x5a }, PackageManager.CERT_INPUT_SHA256))
    }
  }

  @Test fun everyInstalledPackageHasASigner() {
    val all = pm.getInstalledPackages(modern or legacy)
    assertTrue(all.isNotEmpty())
    for (listed in all) {
      check(listed)
      check(pm.getPackageInfo(listed.packageName, modern or legacy))
    }
    for (listed in pm.getInstalledPackages(PackageManager.PackageInfoFlags.of((modern or legacy).toLong()))) check(listed)
  }

  @Suppress("DEPRECATION")
  @Test fun noSignerUnlessAskedFor() {
    for (listed in pm.getInstalledPackages(0)) {
      assertNull(listed.packageName, listed.signingInfo)
      assertNull(listed.packageName, listed.signatures)
    }
  }

  /** The browser, the documents app and the WebView provider are apksim's own packages: their signer says so, not Google. */
  @Test fun standInsDoNotClaimTheirNamesakesSigner() {
    assumeTrue(System.getProperty("apksim.apk") != null)
    for (name in listOf("com.android.chrome", "com.google.android.documentsui", "com.google.android.webview")) {
      assertTrue(name, installed(name))
      val der = pm.getPackageInfo(name, modern).signingInfo!!.apkContentsSigners.single().toByteArray()
      val cert = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der)) as X509Certificate
      assertEquals("CN=apksim stand-in package", cert.subjectX500Principal.name)
      val own = InstrumentationRegistry.getInstrumentation().targetContext.packageName
      assertEquals(PackageManager.SIGNATURE_NO_MATCH, pm.checkSignatures(own, name))
    }
  }

  @Test fun ownSignerIsTheSameInTheList() {
    val own = InstrumentationRegistry.getInstrumentation().targetContext.packageName
    val listed = pm.getInstalledPackages(modern).single { it.packageName == own }
    assertArrayEquals(
      pm.getPackageInfo(own, modern).signingInfo!!.apkContentsSigners[0].toByteArray(),
      listed.signingInfo!!.apkContentsSigners[0].toByteArray(),
    )
  }

  @Suppress("DEPRECATION")
  @Test fun packagesHoldingAPermissionHaveASigner() {
    val held = pm.getPackagesHoldingPermissions(arrayOf(android.Manifest.permission.INTERNET), modern or legacy)
    assertTrue(held.isNotEmpty())
    held.forEach(::check)
    val flags = PackageManager.PackageInfoFlags.of((modern or legacy).toLong())
    val same = pm.getPackagesHoldingPermissions(arrayOf(android.Manifest.permission.INTERNET), flags)
    assertEquals(held.map { it.packageName }.toSet(), same.map { it.packageName }.toSet())
    same.forEach(::check)
  }

  @Suppress("DEPRECATION")
  @Test fun aVersionedQueryNamesTheSigner() {
    val own = InstrumentationRegistry.getInstrumentation().targetContext.packageName
    val version = pm.getPackageInfo(own, 0).longVersionCode
    val flags = PackageManager.PackageInfoFlags.of((modern or legacy).toLong())
    for (asked in listOf(version, PackageManager.VERSION_CODE_HIGHEST.toLong())) {
      check(pm.getPackageInfo(VersionedPackage(own, asked), modern or legacy))
      check(pm.getPackageInfo(VersionedPackage(own, asked), flags))
    }
    assertThrows(PackageManager.NameNotFoundException::class.java) { pm.getPackageInfo(VersionedPackage(own, version + 1), 0) }
  }

  @Suppress("DEPRECATION")
  @Test fun webViewPackageHasASigner() {
    val webView = android.webkit.WebView.getCurrentWebViewPackage()
    assertNotNull(webView)
    assertTrue(webView!!.signingInfo != null || webView.signatures!!.isNotEmpty())
  }

  /** An app checks who signed an update it downloaded before it asks to install it: a copy, not an installed APK. */
  @Suppress("DEPRECATION")
  @Test fun downloadedArchiveHasItsSigner() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val own = pm.getPackageInfo(context.packageName, modern).signingInfo!!.apkContentsSigners[0].toByteArray()
    val copy = java.io.File(context.cacheDir, "update.apk")
    try {
      java.io.File(context.applicationInfo.sourceDir).copyTo(copy, overwrite = true)
      val flags = PackageManager.PackageInfoFlags.of((modern or legacy).toLong())
      for (archive in listOf(pm.getPackageArchiveInfo(copy.path, modern or legacy), pm.getPackageArchiveInfo(copy.path, flags))) {
        assertEquals(context.packageName, archive!!.packageName)
        assertArrayEquals(own, archive.signingInfo!!.apkContentsSigners.single().toByteArray())
        assertArrayEquals(own, archive.signingInfo!!.signingCertificateHistory.single().toByteArray())
        assertArrayEquals(own, archive.signatures!!.single().toByteArray())
        assertTrue("scheme ${archive.signingInfo!!.schemeVersion}", archive.signingInfo!!.schemeVersion >= 2)
        assertTrue(archive.signingInfo!!.publicKeys.isNotEmpty())
      }
      val verified = PackageManager.getVerifiedSigningInfo(copy.path, SigningInfo.VERSION_SIGNING_BLOCK_V2)
      assertArrayEquals(own, verified.apkContentsSigners.single().toByteArray())
      assertNull(pm.getPackageArchiveInfo(copy.path, 0)!!.signingInfo)
      // One byte of the content changed: the certificate in the file is still the app's, and says nothing any more.
      java.io.RandomAccessFile(copy, "rw").use { f ->
        f.seek(100)
        val b = f.read()
        f.seek(100)
        f.write(b xor 1)
      }
      assertNull(pm.getPackageArchiveInfo(copy.path, modern))
      assertThrows(SigningInfoException::class.java) {
        PackageManager.getVerifiedSigningInfo(copy.path, SigningInfo.VERSION_SIGNING_BLOCK_V2)
      }
    } finally {
      copy.delete()
    }
  }

  /** An archive with a v1 signature alone, which its entries' digests make up: checked like the others, installed or not. */
  @Suppress("DEPRECATION")
  @Test fun anArchiveSignedWithV1AloneIsCheckedToo() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val signed = instrumentation.context.assets.open("signing/v1-rsa.apk").use { it.readBytes() }
    // A stored entry, so the changed archive is still a readable one.
    val at = String(signed, Charsets.ISO_8859_1).indexOf("a stored entry")
    assertTrue(at > 0)
    val changed = signed.clone().also { it[at] = 'A'.code.toByte() }
    val file = java.io.File(instrumentation.targetContext.cacheDir, "v1.apk")
    fun archive(bytes: ByteArray): PackageInfo? {
      file.writeBytes(bytes)
      return pm.getPackageArchiveInfo(file.path, modern or legacy)
    }
    fun check() {
      val info = archive(signed)!!
      assertEquals(SigningInfo.VERSION_JAR, info.signingInfo!!.schemeVersion)
      assertArrayEquals(info.signatures!!.single().toByteArray(), info.signingInfo!!.apkContentsSigners.single().toByteArray())
      assertNull(archive(changed))
    }
    try {
      check()
      assumeTrue(System.getProperty("apksim.apk") != null)
      val shadow = Class.forName("org.robolectric.shadow.api.Shadow", true, PackageManager::class.java.classLoader)
        .getMethod("extract", Any::class.java).invoke(null, pm)!!
      val installed = PackageInfo().apply {
        packageName = "dev.apksim.signed"
        applicationInfo = android.content.pm.ApplicationInfo().also { it.packageName = packageName; it.sourceDir = file.path }
      }
      shadow.javaClass.getMethod("installPackage", PackageInfo::class.java).invoke(shadow, installed)
      try {
        check()
      } finally {
        shadow.javaClass.getMethod("removePackage", String::class.java).invoke(shadow, installed.packageName)
      }
    } finally {
      file.delete()
    }
  }

  /** The certificate of the file, also for a file that is an installed package's APK. */
  @Suppress("DEPRECATION")
  @Test fun archiveHasItsSigner() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val archive = pm.getPackageArchiveInfo(context.applicationInfo.sourceDir, modern or legacy)!!
    assertEquals(context.packageName, archive.packageName)
    val own = pm.getPackageInfo(context.packageName, modern).signingInfo!!.apkContentsSigners[0].toByteArray()
    assertArrayEquals(own, archive.signingInfo!!.apkContentsSigners[0].toByteArray())
    assertArrayEquals(own, archive.signatures!![0].toByteArray())
    assertNull(pm.getPackageArchiveInfo(context.applicationInfo.sourceDir, 0)!!.signingInfo)
  }

  /** The file is checked when it is an installed package's too; the package keeps the signer it was installed with. */
  @Suppress("DEPRECATION")
  @Test fun aChangedArchiveOfAnInstalledPackageHasNoInfo() {
    assumeTrue(System.getProperty("apksim.apk") != null)
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val own = pm.getPackageInfo(context.packageName, modern).signingInfo!!.apkContentsSigners[0].toByteArray()
    val copy = java.io.File(context.cacheDir, "installed.apk")
    val shadow = Class.forName("org.robolectric.shadow.api.Shadow", true, PackageManager::class.java.classLoader)
      .getMethod("extract", Any::class.java).invoke(null, pm)!!
    val info = PackageInfo().apply {
      packageName = "dev.apksim.composeapp.archived"
      applicationInfo = android.content.pm.ApplicationInfo().also { it.packageName = packageName; it.sourceDir = copy.path }
    }
    try {
      java.io.File(context.applicationInfo.sourceDir).copyTo(copy, overwrite = true)
      shadow.javaClass.getMethod("installPackage", PackageInfo::class.java).invoke(shadow, info)
      val archive = pm.getPackageArchiveInfo(copy.path, modern or legacy)!!
      assertEquals(context.packageName, archive.packageName)  // the file's own, as on a device, not the record's
      assertArrayEquals(own, archive.signingInfo!!.apkContentsSigners.single().toByteArray())
      assertArrayEquals(own, archive.signatures!!.single().toByteArray())
      assertArrayEquals(own, pm.getPackageInfo(info.packageName, modern).signingInfo!!.apkContentsSigners.single().toByteArray())
      java.io.RandomAccessFile(copy, "rw").use { f ->
        f.seek(100)
        val b = f.read()
        f.seek(100)
        f.write(b xor 1)
      }
      assertNull(pm.getPackageArchiveInfo(copy.path, modern))
      assertNull(pm.getPackageArchiveInfo(copy.path, legacy))
      assertArrayEquals(own, pm.getPackageInfo(info.packageName, modern).signingInfo!!.apkContentsSigners.single().toByteArray())
    } finally {
      shadow.javaClass.getMethod("removePackage", String::class.java).invoke(shadow, info.packageName)
      copy.delete()
    }
  }
}
