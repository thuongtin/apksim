package dev.apksim.dex;

import static org.objectweb.asm.Opcodes.DUP2_X1;
import static org.objectweb.asm.Opcodes.DUP2_X2;
import static org.objectweb.asm.Opcodes.DUP_X1;
import static org.objectweb.asm.Opcodes.DUP_X2;
import static org.objectweb.asm.Opcodes.INVOKESTATIC;
import static org.objectweb.asm.Opcodes.INVOKEVIRTUAL;
import static org.objectweb.asm.Opcodes.POP;
import static org.objectweb.asm.Opcodes.POP2;
import static org.objectweb.asm.Opcodes.SWAP;

import java.util.Map;
import java.util.Set;
import org.objectweb.asm.MethodVisitor;

/**
 * App calls that would show the Mac's interfaces, addresses and name, made about the app's virtual network instead
 * (dev.apksim.DeviceNet; docs/internals/network.md "The virtual network"). Three kinds: a call DeviceNet answers, an
 * argument put in the host's terms before a call, and a result put in the app's after it. The names are the JDK's, which
 * R8 never renames.
 */
final class DeviceNetCalls {
  private DeviceNetCalls() {}

  private static final String DEVICE_NET = "dev/apksim/DeviceNet";
  private static final String HOST = "Ljava/lang/String;", ADDRESS = "Ljava/net/InetAddress;";

  /** The same methods in a subclass of the JDK's: looked up under the class that declares them. */
  private static final Map<String, String> DECLARED_BY = Map.of(
      "javax/net/ssl/SSLSocket", "java/net/Socket",
      "javax/net/ssl/SSLServerSocket", "java/net/ServerSocket",
      "java/net/MulticastSocket", "java/net/DatagramSocket",
      "java/net/Inet6Address", "java/net/InetAddress",
      "javax/net/ssl/SSLSocketFactory", "javax/net/SocketFactory",
      "javax/net/ssl/SSLServerSocketFactory", "javax/net/ServerSocketFactory",
      "java/nio/channels/SocketChannel", "java/nio/channels/NetworkChannel",
      "java/nio/channels/ServerSocketChannel", "java/nio/channels/NetworkChannel",
      "java/nio/channels/DatagramChannel", "java/nio/channels/NetworkChannel",
      "java/nio/channels/MulticastChannel", "java/nio/channels/NetworkChannel");

  /** Answered by DeviceNet's static method of the same name, which takes the receiver, if there is one, first. */
  private static final Set<String> ANSWERED = Set.of(
      "java/net/NetworkInterface.getNetworkInterfaces()Ljava/util/Enumeration;",
      "java/net/NetworkInterface.networkInterfaces()Ljava/util/stream/Stream;",
      "java/net/NetworkInterface.getByName(Ljava/lang/String;)Ljava/net/NetworkInterface;",
      "java/net/NetworkInterface.getByIndex(I)Ljava/net/NetworkInterface;",
      "java/net/NetworkInterface.getByInetAddress(Ljava/net/InetAddress;)Ljava/net/NetworkInterface;",
      "java/net/NetworkInterface.isUp()Z",
      "java/net/NetworkInterface.isLoopback()Z",
      "java/net/NetworkInterface.isPointToPoint()Z",
      "java/net/NetworkInterface.supportsMulticast()Z",
      "java/net/NetworkInterface.getMTU()I",
      "java/net/NetworkInterface.getHardwareAddress()[B",
      "java/net/InetAddress.getLocalHost()Ljava/net/InetAddress;",
      "java/net/InetAddress.getByName(Ljava/lang/String;)Ljava/net/InetAddress;",
      "java/net/InetAddress.getAllByName(Ljava/lang/String;)[Ljava/net/InetAddress;",
      "java/net/Socket.getInetAddress()Ljava/net/InetAddress;",
      "java/net/Socket.toString()Ljava/lang/String;",
      "java/net/ServerSocket.toString()Ljava/lang/String;",
      "java/net/DatagramSocket.connect(Ljava/net/InetAddress;I)V",
      "java/net/DatagramSocket.getInetAddress()Ljava/net/InetAddress;",
      "java/net/DatagramSocket.send(Ljava/net/DatagramPacket;)V",
      "java/net/DatagramSocket.receive(Ljava/net/DatagramPacket;)V",
      "java/net/DatagramPacket.getAddress()Ljava/net/InetAddress;",
      "java/net/DatagramPacket.getSocketAddress()Ljava/net/SocketAddress;",
      "javax/net/SocketFactory.createSocket(Ljava/lang/String;ILjava/net/InetAddress;I)Ljava/net/Socket;",
      "javax/net/SocketFactory.createSocket(Ljava/net/InetAddress;ILjava/net/InetAddress;I)Ljava/net/Socket;",
      "javax/net/ServerSocketFactory.createServerSocket(IILjava/net/InetAddress;)Ljava/net/ServerSocket;",
      "java/nio/channels/NetworkChannel.toString()Ljava/lang/String;");

  /**
   * Calls whose last argument, or last but one before an int or an address, says an address or interface of the app's. A
   * socket's constructor of four says two: where to, and its own.
   */
  private static final Set<String> ARGUMENT = Set.of(
      "java/net/Socket.bind(Ljava/net/SocketAddress;)V",
      "java/net/ServerSocket.bind(Ljava/net/SocketAddress;)V",
      "java/net/ServerSocket.bind(Ljava/net/SocketAddress;I)V",
      "java/net/ServerSocket.<init>(IILjava/net/InetAddress;)V",
      "java/net/Socket.<init>(Ljava/lang/String;I)V",
      "java/net/Socket.<init>(Ljava/net/InetAddress;I)V",
      "java/net/Socket.<init>(Ljava/lang/String;IZ)V",
      "java/net/Socket.<init>(Ljava/net/InetAddress;IZ)V",
      "java/net/Socket.<init>(Ljava/lang/String;ILjava/net/InetAddress;I)V",
      "java/net/Socket.<init>(Ljava/net/InetAddress;ILjava/net/InetAddress;I)V",
      "java/net/DatagramSocket.<init>(ILjava/net/InetAddress;)V",
      "java/net/DatagramSocket.<init>(Ljava/net/SocketAddress;)V",
      "java/net/DatagramSocket.bind(Ljava/net/SocketAddress;)V",
      "java/net/DatagramSocket.connect(Ljava/net/SocketAddress;)V",
      "java/net/DatagramSocket.send(Ljava/net/DatagramPacket;)V",  // a subclass's super.send
      "java/net/DatagramSocket.joinGroup(Ljava/net/SocketAddress;Ljava/net/NetworkInterface;)V",
      "java/net/DatagramSocket.leaveGroup(Ljava/net/SocketAddress;Ljava/net/NetworkInterface;)V",
      "java/net/DatagramSocket.setNetworkInterface(Ljava/net/NetworkInterface;)V",
      "java/net/DatagramSocket.setInterface(Ljava/net/InetAddress;)V",
      "java/nio/channels/NetworkChannel.open(Ljava/net/SocketAddress;)Ljava/nio/channels/SocketChannel;",
      "java/nio/channels/NetworkChannel.send(Ljava/nio/ByteBuffer;Ljava/net/SocketAddress;)I",
      "java/nio/channels/NetworkChannel.join(Ljava/net/InetAddress;Ljava/net/NetworkInterface;)Ljava/nio/channels/MembershipKey;",
      "java/nio/channels/NetworkChannel.join(Ljava/net/InetAddress;Ljava/net/NetworkInterface;Ljava/net/InetAddress;)Ljava/nio/channels/MembershipKey;");

  /** Looks its host up inside the JDK, which knows no virtual interface that a literal names. */
  private static final String NAMED = "java/net/InetSocketAddress.<init>(Ljava/lang/String;I)V";

  /** Channels' calls that take an address last (or before a backlog) but return the channel's own class. */
  private static final Set<String> CHANNEL_ARGUMENT = Set.of(
      "bind(Ljava/net/SocketAddress;)", "bind(Ljava/net/SocketAddress;I)", "connect(Ljava/net/SocketAddress;)",
      "setOption(Ljava/net/SocketOption;Ljava/lang/Object;)");

  /** Calls whose result is an address or interface of the host's, and the DeviceNet method that says it in the app's terms. */
  private static final Map<String, String> RESULT = Map.ofEntries(
      Map.entry("java/net/Socket.getLocalAddress()Ljava/net/InetAddress;", "local"),
      Map.entry("java/net/Socket.getLocalSocketAddress()Ljava/net/SocketAddress;", "local"),
      Map.entry("java/net/Socket.getRemoteSocketAddress()Ljava/net/SocketAddress;", "peer"),
      Map.entry("java/net/ServerSocket.getInetAddress()Ljava/net/InetAddress;", "local"),
      Map.entry("java/net/ServerSocket.getLocalSocketAddress()Ljava/net/SocketAddress;", "local"),
      Map.entry("java/net/DatagramSocket.getLocalAddress()Ljava/net/InetAddress;", "local"),
      Map.entry("java/net/DatagramSocket.getLocalSocketAddress()Ljava/net/SocketAddress;", "local"),
      Map.entry("java/net/DatagramSocket.getRemoteSocketAddress()Ljava/net/SocketAddress;", "peer"),
      Map.entry("java/net/DatagramSocket.getInterface()Ljava/net/InetAddress;", "local"),
      Map.entry("java/net/DatagramSocket.getNetworkInterface()Ljava/net/NetworkInterface;", "shown"),
      Map.entry("java/nio/channels/NetworkChannel.getLocalAddress()Ljava/net/SocketAddress;", "local"),
      Map.entry("java/nio/channels/NetworkChannel.getRemoteAddress()Ljava/net/SocketAddress;", "peer"),
      Map.entry("java/nio/channels/NetworkChannel.receive(Ljava/nio/ByteBuffer;)Ljava/net/SocketAddress;", "peer"),
      Map.entry("java/nio/channels/NetworkChannel.getOption(Ljava/net/SocketOption;)Ljava/lang/Object;", "shown"));

  /** The types whose text says an address, as DEX code declares them. */
  private static final Set<String> SAYS_ADDRESS = Set.of(
      "Ljava/net/Socket;", "Ljavax/net/ssl/SSLSocket;", "Ljava/net/ServerSocket;", "Ljavax/net/ssl/SSLServerSocket;",
      "Ljava/nio/channels/SocketChannel;");

  /** Calls that make text of the object on top of the stack, whose own class they do not name. */
  private static final Set<String> MAKES_TEXT = Set.of(
      "java/lang/Object.toString()Ljava/lang/String;",
      "java/lang/String.valueOf(Ljava/lang/Object;)Ljava/lang/String;",
      "java/util/Objects.toString(Ljava/lang/Object;)Ljava/lang/String;",
      "java/lang/StringBuilder.append(Ljava/lang/Object;)Ljava/lang/StringBuilder;",
      "java/lang/StringBuffer.append(Ljava/lang/Object;)Ljava/lang/StringBuffer;",
      "java/io/PrintStream.print(Ljava/lang/Object;)V",
      "java/io/PrintStream.println(Ljava/lang/Object;)V");

  /**
   * Before a call whose last operand is an object of this declared type (null: not known): a socket about to become text
   * becomes the text it has in the app's terms. The type comes first, since it rules out nearly every call.
   */
  static void beforeText(MethodVisitor mv, String type, String owner, String name, String descriptor) {
    if (type == null || !SAYS_ADDRESS.contains(type) || !MAKES_TEXT.contains(owner + "." + name + descriptor)) return;
    mv.visitMethodInsn(INVOKESTATIC, DEVICE_NET, "text", "(Ljava/lang/Object;)Ljava/lang/Object;", false);
  }

  /** Writes the call of `owner.name descriptor` if it is one of these; else writes nothing and says false. */
  static boolean write(MethodVisitor mv, int opcode, String owner, String name, String descriptor, boolean itf) {
    if (!owner.startsWith("java/net/") && !owner.startsWith("java/nio/channels/") && !owner.startsWith("javax/net/")) return false;
    String key = DECLARED_BY.getOrDefault(owner, owner) + "." + name + descriptor;
    if (ANSWERED.contains(key) && (opcode == INVOKEVIRTUAL || opcode == INVOKESTATIC)) {
      // The receiver as the class that declares the method: DeviceNet has one for each.
      String receiver = opcode == INVOKESTATIC ? "" : "L" + DECLARED_BY.getOrDefault(owner, owner) + ";";
      String answer = key.startsWith("java/net/InetAddress.getByName(") ? "addressByName" : name;  // NetworkInterface has one too
      mv.visitMethodInsn(INVOKESTATIC, DEVICE_NET, answer, "(" + receiver + descriptor.substring(1), false);
      return true;
    }
    if (key.equals(NAMED)) {
      mv.visitInsn(SWAP);
      mv.visitMethodInsn(INVOKESTATIC, DEVICE_NET, "numbered", "(" + HOST + ")" + HOST, false);
      mv.visitInsn(SWAP);
    } else if (takesOwnAddress(key, name, descriptor)) toHost(mv, descriptor);
    else if (!RESULT.containsKey(key)) return false;
    mv.visitMethodInsn(opcode, owner, name, descriptor, itf);
    String result = RESULT.get(key);
    if (result != null) {
      String type = descriptor.substring(descriptor.indexOf(')') + 1);
      mv.visitMethodInsn(INVOKESTATIC, DEVICE_NET, result, "(" + type + ")" + type, false);
    }
    return true;
  }

  private static boolean takesOwnAddress(String key, String name, String descriptor) {
    if (ARGUMENT.contains(key)) return true;
    return key.startsWith("java/nio/channels/NetworkChannel.")
        && CHANNEL_ARGUMENT.contains(name + descriptor.substring(0, descriptor.indexOf(')') + 1));
  }

  /** Converts the argument on top of the stack, or the one below it when an int or a multicast source is on top. */
  private static void toHost(MethodVisitor mv, String descriptor) {
    String arguments = descriptor.substring(1, descriptor.indexOf(')'));
    if (arguments.equals(HOST + "I") || arguments.equals(ADDRESS + "I")) {
      withPort(mv, arguments);
      return;
    }
    if (arguments.equals(HOST + "IZ") || arguments.equals(ADDRESS + "IZ")) {
      mv.visitInsn(DUP_X2);
      mv.visitInsn(POP);
      withPort(mv, arguments.substring(0, arguments.length() - 1));
      mv.visitInsn(DUP2_X1);
      mv.visitInsn(POP2);
      return;
    }
    if (arguments.equals(HOST + "I" + ADDRESS + "I") || arguments.equals(ADDRESS + "I" + ADDRESS + "I")) {
      swapPairs(mv);
      withPort(mv, arguments.substring(0, arguments.length() - ADDRESS.length() - 1));
      swapPairs(mv);
      withPort(mv, ADDRESS + "I");
      return;
    }
    String last = arguments.endsWith("I") ? "I" : arguments.substring(arguments.lastIndexOf('L'));
    String before = arguments.substring(0, arguments.length() - last.length());
    boolean below = last.equals("I") || before.endsWith("Ljava/net/NetworkInterface;");
    String type = below ? before.substring(before.lastIndexOf('L')) : last;
    if (below) mv.visitInsn(SWAP);
    mv.visitMethodInsn(INVOKESTATIC, DEVICE_NET, "toHost", "(" + type + ")" + type, false);
    if (below) mv.visitInsn(SWAP);
  }

  /** Converts a host or address below its port, which may be a name server's: [a, port] to [toHost(a, port), port]. */
  private static void withPort(MethodVisitor mv, String arguments) {
    mv.visitInsn(DUP_X1);
    mv.visitMethodInsn(INVOKESTATIC, DEVICE_NET, "toHost", "(" + arguments + ")" + arguments.substring(0, arguments.length() - 1), false);
    mv.visitInsn(SWAP);
  }

  private static void swapPairs(MethodVisitor mv) {
    mv.visitInsn(DUP2_X2);
    mv.visitInsn(POP2);
  }
}
