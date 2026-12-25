package dev.apksim.composeapp

/**
 * testapks/loader-fixture/netfixture.c (libnetfixture.so): the network interfaces and socket addresses that native code
 * sees. DeviceNetTest compares them with Java's.
 */
object NetFixture {
  init {
    System.loadLibrary("netfixture")
  }

  /** "name index address up" for each IPv4 address of getifaddrs, one a line, or what went wrong. */
  external fun interfaces(): String

  /** "name index address" for each IPv4 address in the kernel's netlink messages. */
  external fun netlink(): String

  /** Datagrams and a connection between sockets at [address], the app's own: "ok", or which call named another. */
  external fun sockets(address: String): String
}
