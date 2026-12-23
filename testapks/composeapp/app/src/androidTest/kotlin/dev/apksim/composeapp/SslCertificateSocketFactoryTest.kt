@file:Suppress("DEPRECATION")

package dev.apksim.composeapp

import android.net.SSLCertificateSocketFactory
import android.net.SSLSessionCache
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SNIMatcher
import javax.net.ssl.SNIServerName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLServerSocket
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
    .addSubjectAlternativeName("server.example").build()
  private val trusted: Array<TrustManager> =
    arrayOf(HandshakeCertificates.Builder().addTrustedCertificate(held.certificate).build().trustManager)
  private val names = CopyOnWriteArrayList<String>()
  // Asked at every hello. A session's own list is that of the connection it was first made for.
  private val heard = object : SNIMatcher(StandardConstants.SNI_HOST_NAME) {
    override fun matches(name: SNIServerName) = true.also { names += name.encoded.decodeToString() }
  }
  private val loopback = InetAddress.getByName("127.0.0.1")

  private val servers = CopyOnWriteArrayList<ServerSocket>()

  private fun serve(alpn: Array<String>, vararg versions: String, answer: (SSLSocket) -> Unit): SSLServerSocket =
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

  private fun web() = serve(emptyArray(), "TLSv1.2") {
    it.inputStream.readHead()
    it.outputStream.write("HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n".toByteArray())
  }

  private fun InputStream.readHead() {
    val head = StringBuilder()
    while (!head.endsWith("\r\n\r\n")) head.append(read().also { if (it < 0) throw IOException("ended") }.toChar())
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
    fun get(host: String, factory: SSLSocketFactory): Int {
      val connection = URL("https://$host:$port/").openConnection() as HttpsURLConnection
      connection.sslSocketFactory = factory
      return connection.responseCode
    }
    val insecure = SSLCertificateSocketFactory.getInsecure(5000, null)
    val secure = factory().apply { setTrustManagers(trusted) }
    for (factory in listOf(insecure, secure)) {
      assertEquals(204, get("localhost", factory))
      assertThrows(SSLException::class.java) { get("127.0.0.1", factory) }  // the certificate has no address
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
