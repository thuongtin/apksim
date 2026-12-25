// The network interfaces and the socket addresses native code sees (DeviceNetTest, through NetFixture): libwebrtc drops an
// interface ConnectivityManager does not name, so native code and Java have to agree on them.
#define _GNU_SOURCE
#include <arpa/inet.h>
#include <errno.h>
#include <ifaddrs.h>
#include <jni.h>
#include <linux/netlink.h>
#include <linux/rtnetlink.h>
#include <net/if.h>
#include <netinet/in.h>
#include <stdio.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/socket.h>
#include <unistd.h>

static char out[4096];
#define FAIL(...) do { snprintf(out, sizeof out, __VA_ARGS__); return out; } while (0)

// "name index address up" for each IPv4 address, one a line, as getifaddrs, if_nametoindex and SIOCGIFFLAGS have them.
static const char *interfaces(void) {
  struct ifaddrs *list;
  size_t n = 0;
  int s = socket(AF_INET, SOCK_DGRAM, 0);
  if (getifaddrs(&list)) FAIL("getifaddrs: errno %d", errno);
  out[0] = 0;
  for (struct ifaddrs *i = list; i; i = i->ifa_next) {
    if (!i->ifa_addr || i->ifa_addr->sa_family != AF_INET) continue;
    char a[INET_ADDRSTRLEN], back[IF_NAMESIZE] = "";
    inet_ntop(AF_INET, &((struct sockaddr_in *)i->ifa_addr)->sin_addr, a, sizeof a);
    unsigned index = if_nametoindex(i->ifa_name);
    if (!if_indextoname(index, back) || strcmp(back, i->ifa_name)) FAIL("%s is %u, which is \"%s\"", i->ifa_name, index, back);
    struct ifreq r = {0};
    strncpy(r.ifr_name, i->ifa_name, IFNAMSIZ - 1);
    if (ioctl(s, SIOCGIFFLAGS, &r)) FAIL("SIOCGIFFLAGS of %s: errno %d", i->ifa_name, errno);
    if ((unsigned short)r.ifr_flags != (unsigned short)i->ifa_flags) FAIL("%s: flags %x and %x", i->ifa_name, r.ifr_flags, i->ifa_flags);
    n += snprintf(out + n, sizeof out - n, "%s %u %s %s\n", i->ifa_name, index, a, i->ifa_flags & IFF_UP ? "up" : "down");
  }
  freeifaddrs(list);
  close(s);
  return out;
}

// The same names from the kernel's netlink messages, which libwebrtc's own getifaddrs reads: one a line, by IPv4 address.
static const char *netlink(void) {
  int s = socket(AF_NETLINK, SOCK_RAW, NETLINK_ROUTE);
  struct { struct nlmsghdr h; struct ifaddrmsg m; } ask = {{sizeof ask, RTM_GETADDR, NLM_F_REQUEST | NLM_F_DUMP, 1, 0}, {.ifa_family = AF_INET}};
  if (s < 0 || send(s, &ask, sizeof ask, 0) < 0) FAIL("netlink: errno %d", errno);
  _Alignas(struct nlmsghdr) char b[16384];
  size_t n = 0;
  out[0] = 0;
  for (int done = 0; !done;) {
    ssize_t r = recv(s, b, sizeof b, 0);
    if (r <= 0) FAIL("netlink: recv %zd, errno %d", r, errno);
    int left = (int)r;
    for (struct nlmsghdr *h = (struct nlmsghdr *)b; NLMSG_OK(h, left); h = NLMSG_NEXT(h, left)) {
      if (h->nlmsg_type == NLMSG_ERROR) FAIL("netlink: an error message");
      if (h->nlmsg_type == NLMSG_DONE) { done = 1; break; }
      struct ifaddrmsg *m = NLMSG_DATA(h);
      if (h->nlmsg_type != RTM_NEWADDR || m->ifa_family != AF_INET) continue;
      int rest = IFA_PAYLOAD(h);
      for (struct rtattr *a = IFA_RTA(m); RTA_OK(a, rest); a = RTA_NEXT(a, rest)) {
        // On a point-to-point interface IFA_ADDRESS is the other end's.
        if (a->rta_type != IFA_LOCAL) continue;
        char name[IF_NAMESIZE] = "?", text[INET_ADDRSTRLEN];
        if_indextoname(m->ifa_index, name);
        inet_ntop(AF_INET, RTA_DATA(a), text, sizeof text);
        n += snprintf(out + n, sizeof out - n, "%s %u %s\n", name, m->ifa_index, text);
      }
    }
  }
  close(s);
  return out;
}

static int named(int s, struct sockaddr_in *a, int peer) {
  socklen_t len = sizeof *a;
  return peer ? getpeername(s, (struct sockaddr *)a, &len) : getsockname(s, (struct sockaddr *)a, &len);
}

// Sockets at the app's own address: each call that names an address names that one, and bytes arrive.
static const char *sockets(const char *address) {
  struct in_addr own;
  if (!inet_aton(address, &own)) FAIL("no address: %s", address);
  struct sockaddr_in at = {.sin_family = AF_INET, .sin_addr = own}, to, from;
#define OWN(what, a) do { if ((a).sin_addr.s_addr != own.s_addr) FAIL("%s is %s, not %s", what, inet_ntoa((a).sin_addr), address); } while (0)
  int a = socket(AF_INET, SOCK_DGRAM, 0), b = socket(AF_INET, SOCK_DGRAM, 0);
  if (bind(a, (struct sockaddr *)&at, sizeof at) || bind(b, (struct sockaddr *)&at, sizeof at)) FAIL("bind to %s: errno %d", address, errno);
  if (named(a, &to, 0)) FAIL("getsockname: errno %d", errno);
  OWN("getsockname", to);
  char text[8] = "";
  socklen_t len = sizeof from;
  if (sendto(b, "one", 4, 0, (struct sockaddr *)&to, sizeof to) != 4) FAIL("sendto: errno %d", errno);
  if (recvfrom(a, text, sizeof text, 0, (struct sockaddr *)&from, &len) != 4 || strcmp(text, "one")) FAIL("recvfrom: errno %d", errno);
  OWN("recvfrom's sender", from);
  if (sendto(a, "two", 4, 0, (struct sockaddr *)&from, sizeof from) != 4) FAIL("the answer: errno %d", errno);
  struct iovec v = {text, sizeof text};
  struct msghdr m = {.msg_name = &from, .msg_namelen = sizeof from, .msg_iov = &v, .msg_iovlen = 1};
  if (recvmsg(b, &m, 0) != 4 || strcmp(text, "two")) FAIL("recvmsg: errno %d", errno);
  OWN("recvmsg's sender", from);
  if (connect(b, (struct sockaddr *)&to, sizeof to) || named(b, &from, 1)) FAIL("a connected datagram socket: errno %d", errno);
  OWN("its getpeername", from);
  close(a);
  close(b);

  int listener = socket(AF_INET, SOCK_STREAM, 0), client = socket(AF_INET, SOCK_STREAM, 0);
  if (bind(listener, (struct sockaddr *)&at, sizeof at) || listen(listener, 1) || named(listener, &to, 0)) FAIL("listen: errno %d", errno);
  if (connect(client, (struct sockaddr *)&to, sizeof to)) FAIL("connect: errno %d", errno);
  len = sizeof from;
  int server = accept(listener, (struct sockaddr *)&from, &len);
  if (server < 0) FAIL("accept: errno %d", errno);
  OWN("accept's peer", from);
  if (named(client, &from, 0)) FAIL("getsockname: errno %d", errno);
  OWN("the client's getsockname", from);
  if (named(client, &from, 1)) FAIL("getpeername: errno %d", errno);
  OWN("the client's getpeername", from);
  close(server);
  close(client);
  close(listener);
  return "ok";
}

JNIEXPORT jstring JNICALL Java_dev_apksim_composeapp_NetFixture_interfaces(JNIEnv *env, jobject self) { return (*env)->NewStringUTF(env, interfaces()); }

JNIEXPORT jstring JNICALL Java_dev_apksim_composeapp_NetFixture_netlink(JNIEnv *env, jobject self) { return (*env)->NewStringUTF(env, netlink()); }

JNIEXPORT jstring JNICALL Java_dev_apksim_composeapp_NetFixture_sockets(JNIEnv *env, jobject self, jstring address) {
  const char *a = (*env)->GetStringUTFChars(env, address, NULL), *r = sockets(a);
  (*env)->ReleaseStringUTFChars(env, address, a);
  return (*env)->NewStringUTF(env, r);
}
