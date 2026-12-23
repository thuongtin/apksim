@file:Suppress("DEPRECATION")

package dev.apksim.composeapp

import android.net.SSLCertificateSocketFactory
import android.net.SSLSessionCache
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HandshakeCompletedListener
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SNIMatcher
import javax.net.ssl.SNIServerName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSession
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.StandardConstants
import javax.net.ssl.TrustManager
import kotlin.concurrent.thread
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The platform's old TLS socket factory: its sockets connect, trust what the app said, check the name when made for one, and
 * carry its ALPN and handshake timeout. The server is this test's own, on the loopback address, for the name "localhost".
 */
@RunWith(AndroidJUnit4::class)
class SslCertificateSocketFactoryTest {
  private val held = HeldCertificate.Builder().commonName("test").addSubjectAlternativeName("localhost")
    .addSubjectAlternativeName("server.example").addSubjectAlternativeName("2001:db8::1")
    .addSubjectAlternativeName("under_score.example").addSubjectAlternativeName("xn--bcher-kva.example").build()
  private val elsewhere = HeldCertificate.Builder().commonName("test").addSubjectAlternativeName("elsewhere.example").build()
  private val trusted: Array<TrustManager> =
    arrayOf(HandshakeCertificates.Builder().addTrustedCertificate(held.certificate).addTrustedCertificate(elsewhere.certificate)
      .build().trustManager)
  private val names = CopyOnWriteArrayList<String>()
  // Asked at every hello. A session's own list is that of the connection it was first made for.
  private val heard = object : SNIMatcher(StandardConstants.SNI_HOST_NAME) {
    override fun matches(name: SNIServerName) = true.also { names += name.encoded.decodeToString() }
  }
  private val loopback = InetAddress.getByName("127.0.0.1")

  private val servers = CopyOnWriteArrayList<ServerSocket>()
  private val requests = AtomicInteger()

  private fun serve(
    alpn: Array<String>, vararg versions: String, held: HeldCertificate = this.held, answer: (SSLSocket) -> Unit,
  ): SSLServerSocket =
    (HandshakeCertificates.Builder().heldCertificate(held).build().sslContext().serverSocketFactory
      .createServerSocket(0, 5, loopback) as SSLServerSocket).also { server ->
      servers += server
      if (versions.isNotEmpty()) server.enabledProtocols = arrayOf(*versions)
      thread(isDaemon = true) {
        while (true) {
          val socket = try { server.accept() as SSLSocket } catch (e: IOException) { break }
          try {
            socket.use {
              it.sslParameters = it.sslParameters.apply {
                applicationProtocols = alpn
                sniMatchers = listOf(heard)
              }
              answer(it)
            }
          } catch (e: IOException) {
            // the client refused the certificate
          }
        }
      }
    }

  /** Answers every connection with one byte, having agreed on h2 if it is offered. */
  private val server = serve(arrayOf("h2")) {
    it.startHandshake()
    it.outputStream.write(7)
  }

  /** TLS 1.2, where a client can ask for another handshake. It reads before it answers, so it would see that. */
  private fun askedFirst() = serve(emptyArray(), "TLSv1.2") { it.outputStream.write(it.inputStream.read()) }

  private fun web(version: String = "TLSv1.2", held: HeldCertificate = this.held) = serve(emptyArray(), version, held = held) {
    it.inputStream.readHead()
    requests.incrementAndGet()
    it.outputStream.write("HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n".toByteArray())
  }

  private fun InputStream.readHead(): String {
    val head = StringBuilder()
    while (!head.endsWith("\r\n\r\n")) head.append(read().also { if (it < 0) throw IOException("ended") }.toChar())
    return head.toString()
  }

  /** Sends whoever asks for "/" on to [url], and answers any other path. */
  private fun sendingTo(url: String) = serve(emptyArray(), "TLSv1.2") {
    val first = it.inputStream.readHead().startsWith("GET / ")
    val answer = if (first) "302 Found\r\nLocation: $url" else "204 No Content"
    it.outputStream.write("HTTP/1.1 $answer\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
  }

  /** An HTTP proxy that takes every tunnel to [port] of this process. */
  private fun proxyTo(port: Int): Proxy {
    val proxy = ServerSocket(0, 5, loopback).also { servers += it }
    thread(isDaemon = true) {
      try {
        while (true) {
          val client = proxy.accept()
          client.getInputStream().readHead()
          val far = Socket(loopback, port)
          client.getOutputStream().write("HTTP/1.1 200 OK\r\n\r\n".toByteArray())
          for ((from, to) in listOf(client to far, far to client)) {
            thread(isDaemon = true) {
              try { from.getInputStream().copyTo(to.getOutputStream()) } catch (e: IOException) { }
              from.close()
              to.close()
            }
          }
        }
      } catch (e: IOException) {
        // closed
      }
    }
    return Proxy(Proxy.Type.HTTP, proxy.localSocketAddress)
  }

  @After fun close() = servers.forEach { it.close() }

  private fun factory(timeout: Int = 5000, cache: SSLSessionCache? = null) =
    SSLCertificateSocketFactory.getDefault(timeout, cache) as SSLCertificateSocketFactory

  // Hidden, as setAlpnProtocols is: an app with its own HTTP client calls them by reflection.
  private fun SSLCertificateSocketFactory.alpnOf(socket: Socket) =
    javaClass.getMethod("getAlpnSelectedProtocol", Socket::class.java).invoke(this, socket) as ByteArray?

  private fun plain() = Socket(loopback, server.localPort)

  private fun Socket.answer() = use { it.getInputStream().read() }

  @Test
  fun aSocketForANameIsVerifiedAndConnected() {
    val factory = factory()
    factory.setTrustManagers(trusted)
    assertEquals(7, factory.createSocket(plain(), "localhost", server.localPort, true).answer())
    assertEquals(7, factory.createSocket("localhost", server.localPort).answer())
    assertEquals(7, factory.createSocket("localhost", server.localPort, null, 0).answer())
    assertEquals(0, factory.createSocket("localhost", server.localPort).use { it.soTimeout })
  }

  @Test
  fun anotherNameAndAnUntrustedChainAreRefused() {
    val factory = factory()
    assertThrows(SSLException::class.java) { factory.createSocket(plain(), "localhost", server.localPort, true) }
    factory.setTrustManagers(trusted)  // the factory made before that is not used again
    val raw = plain()
    val refused = assertThrows(SSLPeerUnverifiedException::class.java) {
      factory.createSocket(raw, "other.example", server.localPort, true)
    }
    assertEquals("Cannot verify hostname: other.example", refused.message)
    raw.use { assertFalse(it.isClosed) }
  }

  @Test
  fun aSecondHandshakeIsNone() {
    val server = askedFirst()
    fun check(from: SSLSocketFactory, times: Int) {
      names.clear()
      val raw = Socket(loopback, server.localPort)
      (from.createSocket(raw, "server.example", server.localPort, true) as SSLSocket).use {
        it.soTimeout = 5000
        repeat(times) { _ -> it.startHandshake() }
        it.outputStream.write(9)
        assertEquals(9, it.inputStream.read())
      }
      assertEquals(listOf("server.example"), names)
    }
    check(factory().apply { setTrustManagers(trusted) }, 1)  // createSocket did the first
    check(SSLContext.getInstance("TLS").apply { init(null, trusted, null) }.socketFactory, 2)
  }

  @Test
  fun anHttpsConnectionThroughAProxyShakesHandsOnce() {
    val connection = URL("https://server.example/").openConnection(proxyTo(web().localPort)) as HttpsURLConnection
    connection.sslSocketFactory = factory().apply { setTrustManagers(trusted) }
    assertEquals(204, connection.responseCode)
    assertEquals(listOf("server.example"), names)
  }

  @Test
  fun anHttpsConnectionChecksTheNameWhateverTheFactory() {
    val port = web().localPort
    val insecure = SSLCertificateSocketFactory.getInsecure(5000, null)
    val secure = factory().apply { setTrustManagers(trusted) }
    for (factory in listOf(insecure, secure)) {
      assertEquals(204, get("https://localhost:$port/", factory))
      assertThrows(SSLException::class.java) { get("https://127.0.0.1:$port/", factory) }  // the certificate has no address
    }
  }

  /** An app's own factory: it shakes hands before it returns its socket (to check a pin, say), and has no unconnected ones. */
  private inner class Early(private val made: (SSLSocket) -> SSLSocket) : SSLSocketFactory() {
    private val inner = SSLContext.getInstance("TLS").apply { init(null, trusted, null) }.socketFactory
    override fun getDefaultCipherSuites(): Array<String> = inner.defaultCipherSuites
    override fun getSupportedCipherSuites(): Array<String> = inner.supportedCipherSuites
    override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket =
      made(inner.createSocket(s, host, port, autoClose) as SSLSocket)
    override fun createSocket(host: String, port: Int): Socket = throw UnsupportedOperationException()
    override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket = throw UnsupportedOperationException()
    override fun createSocket(host: InetAddress, port: Int): Socket = throw UnsupportedOperationException()
    override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket = throw UnsupportedOperationException()
  }

  /** An app's own socket around another, which passes on what such classes usually do and forgets the SSLParameters. */
  private class Around(private val real: SSLSocket) : SSLSocket() {
    override fun getInputStream(): InputStream = real.inputStream
    override fun getOutputStream(): OutputStream = real.outputStream
    override fun close() = real.close()
    override fun isClosed() = real.isClosed
    override fun isConnected() = real.isConnected
    override fun setSoTimeout(timeout: Int) { real.soTimeout = timeout }
    override fun getSoTimeout() = real.soTimeout
    override fun getSupportedCipherSuites(): Array<String> = real.supportedCipherSuites
    override fun getEnabledCipherSuites(): Array<String> = real.enabledCipherSuites
    override fun setEnabledCipherSuites(suites: Array<String>) { real.enabledCipherSuites = suites }
    override fun getSupportedProtocols(): Array<String> = real.supportedProtocols
    override fun getEnabledProtocols(): Array<String> = real.enabledProtocols
    override fun setEnabledProtocols(protocols: Array<String>) { real.enabledProtocols = protocols }
    override fun getSession(): SSLSession = real.session
    override fun addHandshakeCompletedListener(l: HandshakeCompletedListener) = real.addHandshakeCompletedListener(l)
    override fun removeHandshakeCompletedListener(l: HandshakeCompletedListener) = real.removeHandshakeCompletedListener(l)
    override fun startHandshake() = real.startHandshake()
    override fun setUseClientMode(mode: Boolean) { real.useClientMode = mode }
    override fun getUseClientMode() = real.useClientMode
    override fun setNeedClientAuth(need: Boolean) { real.needClientAuth = need }
    override fun getNeedClientAuth() = real.needClientAuth
    override fun setWantClientAuth(want: Boolean) { real.wantClientAuth = want }
    override fun getWantClientAuth() = real.wantClientAuth
    override fun setEnableSessionCreation(flag: Boolean) { real.enableSessionCreation = flag }
    override fun getEnableSessionCreation() = real.enableSessionCreation
  }

  private val early = mapOf(
    "startHandshake" to Early { it.apply { startHandshake() } },
    "getSession" to Early { it.apply { session } },
    "a socket of its own" to Early { Around(it.apply { startHandshake() }) },
  )

  private fun get(url: String, factory: SSLSocketFactory, proxy: Proxy = Proxy.NO_PROXY, verifier: HostnameVerifier? = null): Int {
    val connection = URL(url).openConnection(proxy) as HttpsURLConnection
    connection.sslSocketFactory = factory
    if (verifier != null) connection.hostnameVerifier = verifier
    return connection.responseCode
  }

  /** Each way an early handshake is done, against TLS 1.2 and 1.3, all tried before the ones that went wrong are named. */
  private fun eachEarly(held: HeldCertificate, check: (SSLSocketFactory, SSLServerSocket) -> String?) {
    val wrong = ArrayList<String>()
    for (version in listOf("TLSv1.2", "TLSv1.3")) {
      val server = web(version, held)
      for ((how, factory) in early) check(factory, server)?.let { wrong += "$version, $how: $it" }
    }
    assertEquals(emptyList<String>(), wrong)
  }

  private fun refused(get: () -> Int): String? = try {
    "answered ${get()}"
  } catch (e: SSLPeerUnverifiedException) {
    null
  } catch (e: Exception) {
    e.toString()
  }

  @Test
  fun anotherNameIsRefusedWhenTheFactoryShookHandsItself() {
    eachEarly(elsewhere) { factory, server -> refused { get("https://localhost:${server.localPort}/", factory) } }
    assertEquals(0, requests.get())
  }

  @Test
  fun anotherNameIsRefusedThroughAProxyWhenTheFactoryShookHandsItself() {
    eachEarly(elsewhere) { factory, server ->
      refused { get("https://server.example/", factory, proxyTo(server.localPort)) } ?:
        refused { get("https://[2001:db8::1]/", factory, proxyTo(server.localPort)) }
    }
    assertEquals(0, requests.get())
  }

  @Test
  fun theRightNamePassesWhenTheFactoryShookHandsItself() = eachEarly(held) { factory, server ->
    try {
      val proxy = proxyTo(server.localPort)
      val answers = listOf(
        get("https://localhost:${server.localPort}/", factory),
        get("https://localhost.:${server.localPort}/", factory),
        get("https://server.example/", factory, proxy),
        get("https://server.example./", factory, proxy),
        get("https://[2001:db8::1]/", factory, proxy),
        get("https://under_score.example/", factory, proxy),
      )
      if (answers.all { it == 204 }) null else answers.toString()
    } catch (e: Exception) {
      e.toString()
    }
  }

  @Test
  fun aHostThatIsNoServerNameIsCheckedToo() {
    val jdks = SSLContext.getInstance("TLS").apply { init(null, trusted, null) }.socketFactory
    val platforms = listOf(factory().apply { setTrustManagers(trusted) }, SSLCertificateSocketFactory.getInsecure(5000, null))
    for (factory in early.values + platforms + jdks) {
      val right = proxyTo(web().localPort)
      val wrong = proxyTo(web(held = elsewhere).localPort)
      for (host in listOf("server.example.", "[2001:db8::1]", "under_score.example")) {
        assertEquals(204, get("https://$host/", factory, right))
        assertThrows(SSLPeerUnverifiedException::class.java) { get("https://$host/", factory, wrong) }
      }
    }
  }

  @Test
  fun anInternationalHostIsCheckedByItsAsciiFormWhenTheFactoryShookHandsItself() {
    val url = "https://b\u00fccher.example/"
    eachEarly(held) { factory, server ->
      runCatching { assertEquals(204, get(url, factory, proxyTo(server.localPort))) }.exceptionOrNull()?.toString()
    }
    eachEarly(elsewhere) { factory, server -> refused { get(url, factory, proxyTo(server.localPort)) } }
  }

  @Test
  fun anInternationalHostIsCheckedByItsAsciiFormByThePlatformsFactory() {
    for (factory in listOf(factory().apply { setTrustManagers(trusted) }, SSLCertificateSocketFactory.getInsecure(5000, null))) {
      assertEquals(204, get("https://b\u00fccher.example/", factory, proxyTo(web().localPort)))
      assertThrows(SSLException::class.java) {
        get("https://b\u00fccher.example/", factory, proxyTo(web(held = elsewhere).localPort))
      }
    }
  }

  @Test
  fun aRedirectFromAHostWithADotIsCheckedForItsOwnName() {
    val jdks = SSLContext.getInstance("TLS").apply { init(null, trusted, null) }.socketFactory
    for (factory in early.values + jdks) {
      for (host in listOf("server.example.", "[2001:db8::1]")) {
        assertEquals(204, get("https://$host/", factory, proxyTo(sendingTo("https://localhost/next").localPort)))
        val elsewhere = proxyTo(sendingTo("https://elsewhere.example/next").localPort)  // the same certificate, which lacks that name
        assertThrows(SSLPeerUnverifiedException::class.java) { get("https://$host/", factory, elsewhere) }
      }
    }
  }

  @Test
  fun whatIsRefusedThroughAProxyIsNotTriedWithoutIt() {
    val direct = web().localPort
    val factory = factory().apply { setTrustManagers(trusted) }
    val proxy = proxyTo(web(held = elsewhere).localPort)
    assertThrows(SSLPeerUnverifiedException::class.java) { get("https://localhost:$direct/", factory, proxy) }
    assertEquals(0, requests.get())
    assertEquals(204, get("https://localhost:$direct/", factory))
  }

  @Test
  fun theAppsOwnVerifierIsAsked() = eachEarly(elsewhere) { factory, server ->
    val asked = ArrayList<String>()
    val proxy = proxyTo(server.localPort)
    val yes = HostnameVerifier { host, _ -> asked.add(host) }
    val answers = listOf("server.example", "server.example.").map { get("https://$it/", factory, proxy, yes) }
    val no = runCatching { get("https://server.example/", factory, proxy) { _, _ -> false } }.exceptionOrNull()
    if (answers == listOf(204, 204) && asked == listOf("server.example", "server.example.") && no is IOException) null
    else "$answers, asked $asked, then $no"
  }

  @Test
  fun aHandshakeAfterOneThatFailedFailsToo() {
    for (version in listOf("TLSv1.2", "TLSv1.3")) {
      val server = serve(arrayOf("h2"), version) { it.startHandshake() }
      val nothingTrusted = SSLContext.getInstance("TLS").apply { init(null, null, null) }.socketFactory
      val raw = Socket(loopback, server.localPort)
      (nothingTrusted.createSocket(raw, "server.example", server.localPort, true) as SSLSocket).use {
        it.sslParameters = it.sslParameters.apply { applicationProtocols = arrayOf("h2") }
        assertThrows(SSLException::class.java) { it.startHandshake() }
        assertThrows(IOException::class.java) { it.startHandshake() }
      }
    }
  }

  @Test
  fun aSocketForAnAddressOrNoneChecksTheChainOnly() {
    val factory = factory()
    factory.setTrustManagers(trusted)
    assertEquals(7, factory.createSocket(loopback, server.localPort).answer())
    assertEquals(7, factory.createSocket(loopback, server.localPort, null, 0).answer())
    val later = factory.createSocket()
    later.connect(server.localSocketAddress)
    assertEquals(7, later.answer())
    val untrusted = factory().createSocket(loopback, server.localPort)
    assertThrows(SSLException::class.java) { untrusted.answer() }
  }

  @Test
  fun anInsecureFactoryTakesAnyChainAndName() {
    val factory = SSLCertificateSocketFactory.getInsecure(5000, null)
    assertEquals(7, factory.createSocket(plain(), "other.example", server.localPort, true).answer())
  }

  @Test
  fun alpnAndTheNameSentAreTheApps() {
    val without = factory()
    without.setTrustManagers(trusted)
    val none = without.createSocket(loopback, server.localPort)
    none.answer()
    assertNull(without.alpnOf(none))
    assertEquals(emptyList<String>(), names)
    val factory = factory()  // another, as the JDK resumes the first one's session with the names it was made with
    factory.setTrustManagers(trusted)
    factory.javaClass.getMethod("setAlpnProtocols", Array<ByteArray>::class.java)
      .invoke(factory, arrayOf("h2".toByteArray(), "http/1.1".toByteArray()))
    val socket = factory.createSocket(loopback, server.localPort)
    factory.setHostname(socket, "named.example")
    factory.setUseSessionTickets(socket, true)
    assertEquals(7, socket.getInputStream().read())
    assertEquals("h2", factory.alpnOf(socket)?.decodeToString())
    assertNull(factory.getNpnSelectedProtocol(socket))
    socket.close()
    assertTrue(names.toString(), "named.example" in names)
    assertThrows(IllegalArgumentException::class.java) { factory.setHostname(Socket(), "named.example") }
  }

  @Test
  fun aServerThatDoesNotAnswerTheHandshakeTimesOut() {
    ServerSocket(0, 5, loopback).use { silent ->
      assertThrows(SocketTimeoutException::class.java) { factory(300).createSocket("localhost", silent.localPort) }
      val raw = Socket(loopback, silent.localPort)
      assertThrows(SocketTimeoutException::class.java) { factory(300).createSocket(raw, "localhost", silent.localPort, true) }
      assertTrue(raw.isClosed)  // the caller got no socket to close
    }
  }

  @Test
  fun aSessionCacheIsTakenByAnyContext() {
    val cache = SSLSessionCache(InstrumentationRegistry.getInstrumentation().targetContext)
    val factory = factory(cache = cache)
    factory.setTrustManagers(trusted)
    assertEquals(7, factory.createSocket(plain(), "localhost", server.localPort, true).answer())
    val context = SSLContext.getInstance("TLS")
    context.init(null, null, null)
    SSLSessionCache::class.java.getMethod("install", SSLSessionCache::class.java, SSLContext::class.java).invoke(null, cache, context)
  }
}
