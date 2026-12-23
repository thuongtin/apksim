@file:Suppress("DEPRECATION")

package dev.apksim.composeapp

import android.net.SSLCertificateSocketFactory
import android.net.SSLSessionCache
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.SNIMatcher
import javax.net.ssl.SNIServerName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.StandardConstants
import javax.net.ssl.TrustManager
import kotlin.concurrent.thread
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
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
  private val held = HeldCertificate.Builder().commonName("test").addSubjectAlternativeName("localhost").build()
  private val trusted: Array<TrustManager> =
    arrayOf(HandshakeCertificates.Builder().addTrustedCertificate(held.certificate).build().trustManager)
  private val names = CopyOnWriteArrayList<String>()
  // Asked at every hello. A session's own list is that of the connection it was first made for.
  private val heard = object : SNIMatcher(StandardConstants.SNI_HOST_NAME) {
    override fun matches(name: SNIServerName) = true.also { names += name.encoded.decodeToString() }
  }
  private val loopback = InetAddress.getByName("127.0.0.1")

  /** Answers every connection with one byte, having agreed on h2 if it is offered. */
  private val server: SSLServerSocket =
    (HandshakeCertificates.Builder().heldCertificate(held).build().sslContext().serverSocketFactory
      .createServerSocket(0, 5, loopback) as SSLServerSocket).also { server ->
      thread(isDaemon = true) {
        while (true) {
          val socket = try { server.accept() as SSLSocket } catch (e: IOException) { break }
          try {
            socket.use {
              it.sslParameters = it.sslParameters.apply {
                applicationProtocols = arrayOf("h2")
                sniMatchers = listOf(heard)
              }
              it.startHandshake()
              it.outputStream.write(7)
            }
          } catch (e: IOException) {
            // the client refused the certificate
          }
        }
      }
    }

  @After fun close() = server.close()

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
    val refused = assertThrows(SSLPeerUnverifiedException::class.java) {
      factory.createSocket(plain(), "other.example", server.localPort, true)
    }
    assertEquals("Cannot verify hostname: other.example", refused.message)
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
