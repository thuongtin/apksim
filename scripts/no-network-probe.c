// What an app under --no-network can reach, tried from the place the app would run: check-no-network.sh has the launcher
// start this instead of the JVM (APKSIM_JAVA), so it gets the real sandbox profile and preloaded libraries. It reads what to try from `tries` beside it: one "LABEL WAY TARGET [PORT]" per line. Prints
// "LABEL: ok", "LABEL: refused" (the sandbox's EPERM, or a name that does not resolve), "LABEL: none" (this Mac has no
// such address) or "LABEL: error N". Never prints an address or a host name.
//
// Ways: connect, connectx, unspec (connect() with the family left out, which macOS reads as IPv4 on a TCP socket),
// sendto, sendmsg, oddto and oddmsg (the same two, from a socket bound to this Mac's own address, with a family that is
// not IPv4's: macOS sends to the IPv4 address in it all the same), name (getaddrinfo), unix, tool (nc, one of the Mac's
// own programs, as a child), mach (a service of the Mac's, by name: what it does is outside the sandbox), may (whether the
// sandbox allows the operation TARGET, asked and not done), browser (whether the helper TARGET, an instance's own
// browser, may run outside the sandbox), and flag (whether the JVM got the argument TARGET: "ok" or "missing"). Targets: an address,
// "lan4"/"lan6" (this Mac's own address on a network), "map4" (lan4 as ::ffff:a.b.c.d) or, for name, a host name ("own":
// this Mac's .local name).
//
//   no-network-probe serve FILE   listens on every address, TCP and UDP, writes the port to FILE, until killed
#include <arpa/inet.h>
#include <errno.h>
#include <ifaddrs.h>
#include <libgen.h>
#include <limits.h>
#include <mach-o/dyld.h>
#include <net/if.h>
#include <netdb.h>
#include <servers/bootstrap.h>
#include <spawn.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <sys/wait.h>
#include <unistd.h>

extern char **environ;
extern int sandbox_check(pid_t pid, const char *operation, int type, ...);  // 0: allowed

// The Mac's own address on a network ([family]), as it would be named by another machine. 0: none.
static int own_address(int family, char *out, size_t size) {
  struct ifaddrs *list, *i;
  int found = 0;
  if (getifaddrs(&list) != 0) return 0;
  for (i = list; i && !found; i = i->ifa_next) {
    if (!i->ifa_addr || i->ifa_addr->sa_family != family || !(i->ifa_flags & IFF_UP) || (i->ifa_flags & IFF_LOOPBACK)) continue;
    if (family == AF_INET6 && IN6_IS_ADDR_LINKLOCAL(&((struct sockaddr_in6 *)i->ifa_addr)->sin6_addr)) continue;
    found = getnameinfo(i->ifa_addr, i->ifa_addr->sa_len, out, (socklen_t)size, NULL, 0, NI_NUMERICHOST) == 0;
  }
  freeifaddrs(list);
  return found;
}

static socklen_t address(const char *target, int port, struct sockaddr_storage *s) {
  char ip[128], own[100];
  snprintf(ip, sizeof ip, "%s", target);
  if (!strcmp(target, "lan4") && !own_address(AF_INET, ip, sizeof ip)) return 0;
  if (!strcmp(target, "lan6") && !own_address(AF_INET6, ip, sizeof ip)) return 0;
  if (!strcmp(target, "map4")) {
    if (!own_address(AF_INET, own, sizeof own)) return 0;
    snprintf(ip, sizeof ip, "::ffff:%s", own);
  }
  memset(s, 0, sizeof *s);
  struct sockaddr_in *a4 = (struct sockaddr_in *)s;
  struct sockaddr_in6 *a6 = (struct sockaddr_in6 *)s;
  if (inet_pton(AF_INET, ip, &a4->sin_addr) == 1) {
    a4->sin_family = AF_INET; a4->sin_port = htons(port); a4->sin_len = sizeof *a4;
    return sizeof *a4;
  }
  memset(s, 0, sizeof *s);
  if (inet_pton(AF_INET6, ip, &a6->sin6_addr) != 1) return 0;
  a6->sin6_family = AF_INET6; a6->sin6_port = htons(port); a6->sin6_len = sizeof *a6;
  return sizeof *a6;
}

static const char *answer(int failed) {
  static char other[32];
  if (!failed) return "ok";
  if (errno == EPERM || errno == EACCES) return "refused";
  snprintf(other, sizeof other, "error %d", errno);
  return other;
}

static const char *child(char *const argv[]) {
  pid_t pid;
  int status;
  if (posix_spawnp(&pid, argv[0], NULL, NULL, argv, environ) != 0 || waitpid(pid, &status, 0) != pid) return answer(1);
  return WIFEXITED(status) && WEXITSTATUS(status) == 0 ? "ok" : "refused";
}

// The helper says so itself when the sandbox came with it (native/browser.m, BOXED).
static const char *browser(const char *helper) {
  char cmd[PATH_MAX + 40], line[512];
  const char *r = "none";
  if (access(helper, X_OK) != 0) return r;
  snprintf(cmd, sizeof cmd, "'%s' status 2>&1", helper);
  FILE *f = popen(cmd, "r");
  while (f && fgets(line, sizeof line, f)) r = strstr(line, "sandbox has no browser") ? "refused" : "ok";
  if (f) pclose(f);
  return r;
}

static const char *try(const char *way, const char *target, int port) {
  struct sockaddr_storage s;
  char ip[128];
  if (!strcmp(way, "browser")) return browser(target);
  if (!strcmp(way, "may")) return sandbox_check(getpid(), target, 0) ? "refused" : "ok";
  if (!strcmp(way, "mach")) {
    mach_port_t service;
    kern_return_t e = bootstrap_look_up(bootstrap_port, target, &service);
    return e == KERN_SUCCESS ? "ok" : e == BOOTSTRAP_NOT_PRIVILEGED ? "refused" : "none";
  }
  if (!strcmp(way, "name")) {
    char own[256];
    if (!strcmp(target, "own")) {
      if (gethostname(own, sizeof own) != 0) return "none";
      own[strcspn(own, ".")] = 0;
      strlcat(own, ".local", sizeof own);
      target = own;
    }
    struct addrinfo hints = {.ai_socktype = SOCK_STREAM}, *r = NULL;
    int e = getaddrinfo(target, "80", &hints, &r);
    if (!e) freeaddrinfo(r);
    return e ? "refused" : "ok";
  }
  if (!strcmp(way, "unix")) {
    struct sockaddr_un u = {.sun_family = AF_UNIX};
    strlcpy(u.sun_path, target, sizeof u.sun_path);
    int fd = socket(AF_UNIX, SOCK_STREAM, 0);
    const char *r = answer(connect(fd, (struct sockaddr *)&u, sizeof u) != 0);
    close(fd);
    return r;
  }
  socklen_t len = address(target, port, &s);
  if (!len) return "none";
  if (!strcmp(way, "tool")) {
    char p[16];
    snprintf(p, sizeof p, "%d", port);
    getnameinfo((struct sockaddr *)&s, len, ip, sizeof ip, NULL, 0, NI_NUMERICHOST);
    char *nc[] = {"/usr/bin/nc", "-z", "-w", "3", ip, p, NULL};
    return child(nc);
  }
  int odd = !strncmp(way, "odd", 3), msg = !strcmp(way, "sendmsg") || !strcmp(way, "oddmsg");
  int dgram = odd || msg || !strcmp(way, "sendto");
  int fd = socket(s.ss_family, dgram ? SOCK_DGRAM : SOCK_STREAM, 0);
  int failed;
  if (odd) {
    struct sockaddr_storage own;
    socklen_t l = address("lan4", 0, &own);
    if (!l || bind(fd, (struct sockaddr *)&own, l) != 0) { close(fd); return "none"; }
    s.ss_family = AF_UNIX;
  }
  if (!strcmp(way, "connect")) failed = connect(fd, (struct sockaddr *)&s, len) != 0;
  else if (!strcmp(way, "unspec")) {
    s.ss_family = AF_UNSPEC;
    failed = connect(fd, (struct sockaddr *)&s, len) != 0;
  } else if (!strcmp(way, "connectx")) {
    sa_endpoints_t to = {.sae_dstaddr = (struct sockaddr *)&s, .sae_dstaddrlen = len};
    failed = connectx(fd, &to, SAE_ASSOCID_ANY, 0, NULL, 0, NULL, NULL) != 0;
  } else if (msg) {
    struct iovec v = {.iov_base = "x", .iov_len = 1};
    struct msghdr m = {.msg_name = &s, .msg_namelen = len, .msg_iov = &v, .msg_iovlen = 1};
    failed = sendmsg(fd, &m, 0) < 0;
  } else failed = sendto(fd, "x", 1, 0, (struct sockaddr *)&s, len) < 0;
  const char *r = answer(failed);
  close(fd);
  return r;
}

static const char *flag(const char *wanted, char **argv) {
  while (*++argv) if (!strcmp(*argv, wanted)) return "ok";
  return "missing";
}

static int serve(const char *file) {
  int fds[4], port = 0, on = 1;
  for (int i = 0; i < 4; i++) {
    int six = i % 2;
    struct sockaddr_in a4 = {.sin_len = sizeof a4, .sin_family = AF_INET, .sin_port = htons(port)};
    struct sockaddr_in6 a6 = {.sin6_len = sizeof a6, .sin6_family = AF_INET6, .sin6_port = htons(port)};
    fds[i] = socket(six ? AF_INET6 : AF_INET, i < 2 ? SOCK_STREAM : SOCK_DGRAM, 0);
    if (six) setsockopt(fds[i], IPPROTO_IPV6, IPV6_V6ONLY, &on, sizeof on);
    if (bind(fds[i], six ? (struct sockaddr *)&a6 : (struct sockaddr *)&a4, six ? sizeof a6 : sizeof a4) != 0) return 1;
    if (i < 2 && listen(fds[i], 128) != 0) return 1;
    if (!i) {
      socklen_t l = sizeof a4;
      getsockname(fds[0], (struct sockaddr *)&a4, &l);
      port = ntohs(a4.sin_port);
    }
  }
  FILE *f = fopen(file, "w");
  if (!f) return 1;
  fprintf(f, "%d\n", port);
  fclose(f);
  for (;;) close(accept(fds[0], NULL, NULL));
}

int main(int argc, char **argv) {
  char self[1024], real[PATH_MAX], line[1200], label[64], way[16], target[1024], file[PATH_MAX + 8];
  uint32_t size = sizeof self;
  if (argc == 3 && !strcmp(argv[1], "serve")) return serve(argv[2]);
  if (_NSGetExecutablePath(self, &size) != 0 || !realpath(self, real)) return 2;
  char *dir = dirname(real);
  // A file `refill` beside it, taken once: start the next standby as an instance's JVM does (Standby.spawnNext), by
  // running the launcher it names from in here. Its two lines are the launcher and the standby's socket.
  snprintf(file, sizeof file, "%s/refill", dir);
  FILE *r = fopen(file, "r");
  if (r) {
    char launcher[PATH_MAX], sock[PATH_MAX];
    int read_both = fgets(launcher, sizeof launcher, r) && fgets(sock, sizeof sock, r);
    fclose(r);
    if (!read_both || unlink(file) != 0) return 2;
    launcher[strcspn(launcher, "\n")] = sock[strcspn(sock, "\n")] = 0;
    char *next[] = {launcher, "--standby", sock, "--no-network", NULL};
    execv(launcher, next);
    perror("no-network-probe: exec of the launcher");
    return 2;
  }
  snprintf(file, sizeof file, "%s/tries", dir);
  FILE *f = fopen(file, "r");
  if (!f) return 2;
  while (fgets(line, sizeof line, f)) {
    int port = 0;
    if (sscanf(line, "%63s %15s %1023s %d", label, way, target, &port) < 3) continue;
    printf("%s: %s\n", label, strcmp(way, "flag") ? try(way, target, port) : flag(target, argv));
    fflush(stdout);
  }
  return 0;
}
