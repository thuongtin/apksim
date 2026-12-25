package dev.apksim.composeapp

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.net.ConnectException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.DatagramChannel
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import javax.net.ServerSocketFactory
import javax.net.SocketFactory
import javax.net.ssl.SSLServerSocketFactory
import kotlin.concurrent.thread
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith

/**
 * The device's network as java.net, ConnectivityManager and native code have it: one and the same, and on apksim nothing
 * of the computer's (dev.apksim.VirtualNetwork). What is not marked apksim's holds on a device too.
 */
@RunWith(AndroidJUnit4::class)
class DeviceNetTest {
  @get:Rule val timeout: Timeout = Timeout.seconds(60)

  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val cm = instrumentation.targetContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
  private val apksim = Build.FINGERPRINT == "robolectric" ||
    System.getProperties().stringPropertyNames().any { it.startsWith("apksim.") }

  /** The Linux image shows its container's interfaces, which native code there asks the kernel about. */
  private fun onAMac() = assumeTrue("apksim's virtual network, on a Mac",
    apksim && System.getProperties().getProperty("os.name").orEmpty().startsWith("Mac"))

  private fun shell(command: String): String {
    val pfd = instrumentation.uiAutomation.executeShellCommand(command)
    return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes().decodeToString() }
  }

  private fun interfaces() = NetworkInterface.getNetworkInterfaces().toList()

  /** The address ConnectivityManager gives the default network. */
  private fun own(): InetAddress {
    val link = cm.getLinkProperties(cm.activeNetwork)
    assumeTrue("the device has an IPv4 network", link?.linkAddresses.orEmpty().any { it.address is Inet4Address })
    return link!!.linkAddresses.first { it.address is Inet4Address }.address
  }

  /** The computer's interfaces: a reflective call goes to the JDK, which the app's own code does not reach. */
  private fun computers() =
    (NetworkInterface::class.java.getMethod("getNetworkInterfaces").invoke(null) as java.util.Enumeration<*>).toList().map { it as NetworkInterface }

  @Test fun theInterfacesAreAPhones() {
    onAMac()
    val shown = interfaces()
    val names = shown.map { it.name }
    assertTrue("$names", names.first() == "lo" && names.contains("wlan0") && names.all { Regex("lo|wlan0|rmnet_data0|tun\\d+").matches(it) })
    assertEquals(names, shown.map { it.displayName })
    val addresses = shown.filter { !it.isLoopback }.flatMap { it.inetAddresses.toList() }.map { it.address.toList() }.toSet()
    val real = computers().filter { !it.isLoopback }
    val common = real.flatMap { it.inetAddresses.toList() }.map { it.address.toList() }.filter { it in addresses }
    assertTrue("${common.size} addresses of the computer's are shown", common.isEmpty())
    for (ni in real) assertNull("the computer's ${ni.name}", NetworkInterface.getByName(ni.name))
    for (ni in shown) {
      assertNull("${ni.name}'s hardware address", ni.hardwareAddress)
      assertEquals(ni, NetworkInterface.getByName(ni.name))
      assertEquals(ni, NetworkInterface.getByIndex(ni.index))
      assertTrue(ni.name, ni.isUp)
    }
  }

  @Test fun theNamesOfTheNetworkAreItsInterfaces() {
    val own = own()
    val link = cm.getLinkProperties(cm.activeNetwork)!!
    val ni = NetworkInterface.getByInetAddress(own)
    assertEquals(link.interfaceName, ni.name)
    assertEquals(link.linkAddresses.first { it.address == own }.prefixLength, ni.interfaceAddresses.first { it.address == own }.networkPrefixLength.toInt())
  }

  /** The router is on the made-up subnet, the name server the carrier's, and WifiManager says the same ones. */
  @Test fun theRouterIsOfTheAppsNetwork() {
    onAMac()
    val own = own().address
    val link = cm.getLinkProperties(cm.activeNetwork)!!
    val router = InetAddress.getByAddress(byteArrayOf(own[0], own[1], own[2], 1))
    assertEquals(listOf(router), link.routes.filter { it.isDefaultRoute }.mapNotNull { it.gateway }.filterIsInstance<Inet4Address>())
    val dns = link.dnsServers.single()
    assertEquals("$dns", 10, dns.address[0].toInt())
    val dhcp = (instrumentation.targetContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).dhcpInfo
    fun address(bits: Int) = InetAddress.getByAddress(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(bits).array())
    assertEquals(listOf(own(), router, dns, router), listOf(dhcp.ipAddress, dhcp.gateway, dhcp.dns1, dhcp.serverAddress).map(::address))
  }

  /** A made-up access point of the data slot's, for an app that may know where the device is, and nothing for one that may not. */
  @Test fun theAccessPointNeedsTheLocationPermission() {
    assumeTrue("apksim's access point", apksim)
    val context = instrumentation.targetContext
    val location = Manifest.permission.ACCESS_FINE_LOCATION
    val wifi = context.getSystemService(WifiManager::class.java)
    fun point() = wifi.connectionInfo.let { it.ssid to it.bssid }
    val granted = context.checkSelfPermission(location) == PackageManager.PERMISSION_GRANTED
    if (!granted) {
      assertEquals(WifiManager.UNKNOWN_SSID to "02:00:00:00:00:00", point())
      instrumentation.uiAutomation.grantRuntimePermission(context.packageName, location)
    }
    try {
      val (ssid, bssid) = point()
      assertTrue(ssid, Regex("\"[A-Z][A-Za-z ]+ \\d{4}\"").matches(ssid))
      assertTrue(bssid, Regex("[0-9a-f][26ae](:[0-9a-f]{2}){5}").matches(bssid) && !bssid.startsWith("02:"))
      assertEquals("the same each time", ssid to bssid, point())
    } finally {
      if (!granted) instrumentation.uiAutomation.revokeRuntimePermission(context.packageName, location)
    }
  }

  @Test fun nativeCodeSeesTheSameInterfaces() {
    val java = interfaces().flatMap { ni -> ni.inetAddresses.toList().filterIsInstance<Inet4Address>().map { "${ni.name} ${ni.index} ${it.hostAddress}" } }.sorted()
    assertTrue("$java", java.any { it.startsWith("lo ") })
    assertEquals(java, NetFixture.interfaces().lines().filter { it.isNotEmpty() }.map { it.removeSuffix(" up") }.sorted())
    assertEquals(java, NetFixture.netlink().lines().filter { it.isNotEmpty() }.sorted())
  }

  @Test fun aNativeSocketIsAtTheAppsAddress() = assertEquals("ok", NetFixture.sockets(own().hostAddress!!))

  @Test fun theLocalHostIsLocalhost() {
    val here = InetAddress.getLocalHost()
    assertEquals("localhost" to "127.0.0.1", here.hostName to here.hostAddress)
  }

  /** No reverse lookup of the app's own address may tell the computer's name. */
  @Test fun theAppsAddressHasNoNameOfTheComputers() {
    onAMac()
    val own = own()
    assertEquals(own.hostAddress, InetAddress.getByAddress(own.address).canonicalHostName)
  }

  @Test fun socketsAreAtTheAppsAddress() {
    val own = own()
    ServerSocket().use { server ->
      server.bind(InetSocketAddress(own, 0))
      assertEquals(own, server.inetAddress)
      assertEquals(InetSocketAddress(own, server.localPort), server.localSocketAddress)
      Socket(own, server.localPort).use { client ->
        server.accept().use { accepted ->
          assertEquals(listOf(own, own), listOf(client.localAddress, client.inetAddress))
          assertEquals(client.localSocketAddress, accepted.remoteSocketAddress)
          assertEquals(own, accepted.inetAddress)
          client.getOutputStream().write(7)
          assertEquals(7, accepted.getInputStream().read())
        }
      }
    }
    DatagramSocket(0, own).use { a ->
      DatagramSocket(InetSocketAddress(own, 0)).use { b ->
        assertEquals(own, a.localAddress)
        b.send(DatagramPacket(byteArrayOf(1, 2), 2, own, a.localPort))
        val got = DatagramPacket(ByteArray(2), 2)
        a.receive(got)
        assertArrayEquals(byteArrayOf(1, 2), got.data)
        assertEquals(b.localSocketAddress, got.socketAddress)
      }
    }
  }

  /** A packet is the app's: sent, received into or filled in by its socket, it says no address of the computer's. */
  @Test fun aPacketKeepsTheAppsAddress() {
    val own = own()
    // Not through the app's own calls, which would show the virtual address of either.
    fun raw(p: DatagramPacket) = DatagramPacket::class.java.getMethod("getAddress").invoke(p)
    DatagramSocket(0, own).use { a ->
      DatagramSocket(0, own).use { b ->
        a.soTimeout = 5000
        b.soTimeout = 5000
        val packet = DatagramPacket(byteArrayOf(9, 1, 2), 1, 2, own, a.localPort)
        repeat(2) {
          b.send(packet)
          assertEquals("sent", own, raw(packet))
          val got = DatagramPacket(ByteArray(4), 4)
          a.receive(got)
          assertArrayEquals(byteArrayOf(1, 2), got.data.copyOf(got.length))
          assertEquals("received", own, raw(got))
          a.send(got)
          b.receive(DatagramPacket(ByteArray(4), 4))
        }
        b.connect(own, a.localPort)
        val unaddressed = DatagramPacket(byteArrayOf(3), 1)
        b.send(unaddressed)
        assertEquals("filled in", own to a.localPort, raw(unaddressed) to unaddressed.port)
      }
    }
  }

  /** A socket class of the app's sends as the platform's does, whether it has a send of its own or not. */
  @Test fun aSocketOfTheAppsSendsToItsAddress() {
    val own = own()
    class Counting : DatagramSocket(0, own) {
      var received = 0
      override fun receive(p: DatagramPacket) { super.receive(p); received++ }
    }
    class Sending : DatagramSocket(0, own) {
      var given: InetAddress? = null
      override fun send(p: DatagramPacket) { given = p.address; super.send(p) }
    }
    Counting().use { inherits ->
      Sending().use { sends ->
        inherits.soTimeout = 5000
        sends.soTimeout = 5000
        for ((from, to) in listOf<Pair<DatagramSocket, DatagramSocket>>(inherits to sends, sends to inherits)) {
          from.send(DatagramPacket(byteArrayOf(7), 1, own, to.localPort))
          val got = DatagramPacket(ByteArray(1), 1)
          to.receive(got)
          assertEquals("the sender", own to from.localPort, got.address to got.port)
        }
        assertEquals(1, inherits.received)
        assertEquals("what its own send is given", own, sends.given)
      }
    }
  }

  /** The same of a socket factory of the app's that makes its sockets the platform's way. */
  @Test fun aFactoryOfTheAppsConnectsToItsAddress() {
    val own = own()
    class Inherits : android.net.SSLCertificateSocketFactory(0)
    ServerSocket(0, 5, own).use { server ->
      val factory: javax.net.SocketFactory = Inherits()
      factory.createSocket(own, server.localPort).use { assertEquals(own, it.inetAddress) }
      factory.createSocket(own, server.localPort, own, 0).use { assertEquals(own, it.inetAddress) }
    }
  }

  /** A link-local address names its interface, and is written out with that name. */
  @Test fun aLinkLocalAddressIsReachedByItsText() {
    val own = interfaces().filter { it.isUp }.flatMap { it.inetAddresses.toList() }.firstOrNull { it is Inet6Address && it.isLinkLocalAddress }
    assumeTrue("the device has a link-local address", own != null)
    val text = own!!.hostAddress!!
    val name = NetworkInterface.getByInetAddress(own).name
    assertTrue(text, text.endsWith("%$name"))
    assertEquals(listOf(own to text, own to text), (InetAddress.getAllByName(text).toList() + InetAddress.getByName("[$text]")).map { it to it.hostAddress })
    val other = InetAddress.getByName("fe80::1%$name").hostAddress!!
    assertTrue(other, other.endsWith(":1%$name"))
    ServerSocket().use { server ->
      server.bind(InetSocketAddress(text, 0))
      server.soTimeout = 5000
      val port = server.localPort
      val ways = mapOf<String, () -> Socket>(
        "Socket" to { Socket(text, port) },
        "factory" to { SocketFactory.getDefault().createSocket(text, port) },
        "InetSocketAddress" to { Socket().apply { connect(InetSocketAddress(text, port), 5000) } },
      )
      for ((way, connect) in ways) connect().use { client ->
        server.accept().use { accepted -> assertEquals(way, listOf(own, own), listOf(client.inetAddress, accepted.inetAddress)) }
      }
    }
  }

  /** Every other call that makes a connected socket, with the address and with its digits as the host. */
  @Test fun aConnectedSocketReachesTheAppsAddress() {
    val own = own()
    val digits = own.hostAddress!!
    val platform = SocketFactory.getDefault()
    ServerSocket().use { server ->
      server.bind(InetSocketAddress(own, 0))
      val port = server.localPort
      val ways = mapOf<String, () -> Socket>(
        "Socket(host)" to { Socket(digits, port) },
        "Socket(address, own)" to { Socket(own, port, own, 0) },
        "Socket(host, own)" to { Socket(digits, port, own, 0) },
        "factory(address)" to { platform.createSocket(own, port) },
        "factory(host)" to { platform.createSocket(digits, port) },
        "factory(address, own)" to { platform.createSocket(own, port, own, 0) },
        "factory(host, own)" to { platform.createSocket(digits, port, own, 0) },
      )
      server.soTimeout = 5000
      for ((way, connect) in ways) connect().use { client ->
        server.accept().use { accepted ->
          assertEquals(way, listOf(own, own, own), listOf(client.inetAddress, client.localAddress, accepted.inetAddress))
        }
      }
    }
  }

  @Test fun aUrlReachesTheAppsAddress() = aUrlReaches(own())

  /** Its host names the interface too: http://[fe80::...%wlan0]:8080/. */
  @Test fun aUrlReachesTheAppsLinkLocalAddress() {
    val own = interfaces().filter { it.isUp }.flatMap { it.inetAddresses.toList() }.firstOrNull { it is Inet6Address && it.isLinkLocalAddress }
    assumeTrue("the device has a link-local address", own != null)
    aUrlReaches(own!!)
  }

  private fun aUrlReaches(own: InetAddress) {
    val host = if (own is Inet6Address) "[${own.hostAddress}]" else own.hostAddress
    ServerSocket().use { server ->
      server.bind(InetSocketAddress(own, 0))
      server.soTimeout = 5000
      thread {
        server.accept().use {
          it.getInputStream().read(ByteArray(4096))
          it.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok".toByteArray())
        }
      }
      val connection = URL("http://$host:${server.localPort}/").openConnection().apply { connectTimeout = 5000; readTimeout = 5000 }
      assertEquals("ok", connection.getInputStream().use { it.readBytes().decodeToString() })
    }
  }

  /** A factory of the app's own is handed the address the app gave: the computer's would tell it. */
  @Test fun theAppsFactoryIsGivenTheAppsAddress() {
    val own = own()
    val given = mutableListOf<Any?>()
    val factory: SocketFactory = object : SocketFactory() {
      private fun made(vararg what: Any?) = Socket().also { given.addAll(what) }
      override fun createSocket(host: String?, port: Int) = made(host)
      override fun createSocket(host: String?, port: Int, local: InetAddress?, localPort: Int) = made(host, local)
      override fun createSocket(address: InetAddress?, port: Int) = made(address)
      override fun createSocket(address: InetAddress?, port: Int, local: InetAddress?, localPort: Int) = made(address, local)
    }
    factory.createSocket(own, 1).close()
    factory.createSocket(own.hostAddress, 1).close()
    factory.createSocket(own, 1, own, 0).close()
    factory.createSocket(own.hostAddress, 1, own, 0).close()
    assertEquals(listOf(own, own.hostAddress, own, own, own.hostAddress, own), given)
  }

  /** A server factory's sockets listen on the app's address; one of the app's own is handed that address. */
  @Test fun aServerFactoryListensAtTheAppsAddress() {
    val own = own()
    ServerSocketFactory.getDefault().createServerSocket(0, 5, own).use { server ->
      assertEquals(own, server.inetAddress)
      Socket(own, server.localPort).use { assertEquals(own, it.inetAddress) }
    }
    (SSLServerSocketFactory.getDefault() as SSLServerSocketFactory).createServerSocket(0, 5, own).use { assertEquals(own, it.inetAddress) }
    val given = mutableListOf<InetAddress?>()
    val factory = object : ServerSocketFactory() {
      override fun createServerSocket(port: Int) = ServerSocket(port)
      override fun createServerSocket(port: Int, backlog: Int) = ServerSocket(port, backlog)
      override fun createServerSocket(port: Int, backlog: Int, address: InetAddress?): ServerSocket {
        given += address
        return ServerSocket(port, backlog, address)
      }
    }
    factory.createServerSocket(0, 5, own).use { assertEquals(own, it.inetAddress) }
    assertEquals(listOf<InetAddress?>(own), given)
  }

  /** The old constructors that say whether it is a stream. */
  @Test fun aStreamSocketReachesTheAppsAddress() {
    val own = own()
    ServerSocket(0, 5, own).use { server ->
      Socket(own, server.localPort, true).use { assertEquals(own, it.inetAddress) }
      Socket(own.hostAddress, server.localPort, true).use { assertEquals(own, it.inetAddress) }
    }
  }

  /** What an app logs of a socket: by itself, in a string template, and through the calls that take any object. */
  @Test fun aSocketsTextSaysTheAppsAddress() {
    val own = own()
    fun said(what: String, times: Int, vararg texts: String) {
      val address = Regex("(?<![\\w.])" + Regex.escape(own.hostAddress!!) + "(?![\\w.])")
      for ((i, text) in texts.withIndex()) assertEquals("$what's text $i does not say the app's address", times, address.findAll(text).count())
    }
    ServerSocket(0, 5, own).use { server ->
      said("a server socket", 1, server.toString(), "$server", "<$server>", StringBuffer().append(server).toString())
      Socket(own, server.localPort).use { said("a socket", 1, it.toString(), "$it", "<$it>", java.util.Objects.toString(it)) }
    }
    ServerSocketChannel.open().use { server ->
      server.bind(InetSocketAddress(own, 0))
      said("a server channel's socket", 1, "<${server.socket()}>")
      SocketChannel.open(server.localAddress).use {
        said("a channel", 2, it.toString(), "<$it>")
        said("a channel's socket", 1, "<${it.socket()}>")
      }
    }
    val none: Socket? = if (own.isLoopbackAddress) Socket() else null
    assertEquals("<null>", "<$none>")
  }

  /** A connection that fails says where it was going as the app said it, whichever way the network is to blame. */
  @Test fun aFailedConnectionNamesTheAppsAddress() {
    onAMac()
    val own = own()
    val theirs = computers().flatMap { it.inetAddresses.toList() }.filter { !it.isLoopbackAddress }.map { it.hostAddress!! }
    fun names(e: Exception) {
      val message = e.message!!
      assertTrue("the message does not name the app's address", own.hostAddress!! in message)
      assertTrue("the message names the computer's address", theirs.none { it in message })
    }
    ServerSocket(0, 5, own).use { server ->
      val to = InetSocketAddress(own, server.localPort)
      // Connected, and then the network changes: it says so once the factory is done.
      fun changing(command: String): SocketFactory = object : SocketFactory() {
        override fun createSocket(address: InetAddress?, port: Int) = Socket(address, port).also { shell("apksim network $command") }
        override fun createSocket(host: String?, port: Int) = throw UnsupportedOperationException()
        override fun createSocket(host: String?, port: Int, local: InetAddress?, localPort: Int) = throw UnsupportedOperationException()
        override fun createSocket(address: InetAddress?, port: Int, local: InetAddress?, localPort: Int) = throw UnsupportedOperationException()
      }
      try {
        names(assertThrows(ConnectException::class.java) { changing("latency 300").createSocket(own, server.localPort) })
        names(assertThrows(SocketTimeoutException::class.java) { Socket().use { it.connect(to, 100) } })
        shell("apksim network online")
        names(assertThrows(ConnectException::class.java) { changing("offline").createSocket(own, server.localPort) })
        names(assertThrows(ConnectException::class.java) { Socket().use { it.connect(to) } })
      } finally {
        shell("apksim network online")
      }
    }
  }

  @Test fun channelsAreAtTheAppsAddress() {
    val own = own()
    ServerSocketChannel.open().use { server ->
      server.bind(InetSocketAddress(own, 0))
      val at = server.localAddress as InetSocketAddress
      assertEquals(own, at.address)
      SocketChannel.open(at).use { client ->
        server.accept().use { accepted ->
          assertEquals(at, client.remoteAddress)
          assertEquals(client.localAddress, accepted.remoteAddress)
          assertEquals(own, (client.localAddress as InetSocketAddress).address)
        }
      }
    }
    DatagramChannel.open().use { a ->
      DatagramChannel.open().use { b ->
        a.bind(InetSocketAddress(own, 0))
        b.bind(InetSocketAddress(own, 0))
        b.send(ByteBuffer.wrap(byteArrayOf(5)), a.localAddress)
        assertEquals(b.localAddress, a.receive(ByteBuffer.allocate(4)))
      }
    }
  }

  /** The interfaces go and come with the radios, for native code too. */
  @Test fun theInterfacesFollowTheRadios() {
    onAMac()
    val before = interfaces().map { it.name }
    try {
      shell("apksim network cellular on")
      shell("apksim network wifi off")
      assertEquals(listOf("lo", "rmnet_data0"), interfaces().map { it.name })
      assertEquals("rmnet_data0", cm.getLinkProperties(cm.activeNetwork)!!.interfaceName)
      nativeCodeSeesTheSameInterfaces()
      socketsAreAtTheAppsAddress()
      shell("apksim network offline")
      assertEquals(listOf("lo"), interfaces().map { it.name })
      nativeCodeSeesTheSameInterfaces()
    } finally {
      for (back in listOf("online", "wifi on", "cellular off")) shell("apksim network $back")
    }
    assertEquals(before, interfaces().map { it.name })
  }
}
