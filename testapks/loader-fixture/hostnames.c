// The Mac's own names through every lookup an app's .so can import, taken from the built libelfloader by the same
// bionic_lookup the loader uses (bionic_names.c has the rule). Run by scripts/native-loader-check.sh on a Mac. It uses
// this machine's real names and addresses, and prints neither: a failure names the function and the kind of name.
//
//   hostnames work/runtime/libelfloader.dylib
#include <arpa/nameser.h>
#include <dlfcn.h>
#include <ifaddrs.h>
#include <netdb.h>
#include <netinet/in.h>
#include <resolv.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>
#include <sys/socket.h>
#include <unistd.h>

// Android's numbers.
enum { A_AF_INET = 2, A_AF_INET6 = 10, A_EAI_NONAME = 8, A_HOST_NOT_FOUND = 1 };
struct a_addrinfo { int flags, family, socktype, protocol; socklen_t len; char *canon; void *addr; struct a_addrinfo *next; };
struct a_sockaddr_in { uint16_t family, port; uint8_t addr[4]; char zero[8]; };

static void *(*lookup)(const char *);
static int failures;

static void check(int ok, const char *function, const char *what) {
  if (ok) return;
  fprintf(stderr, "hostnames: FAIL %s: %s\n", function, what);
  failures++;
}

static int (*gai)(const char *, const char *, const void *, struct a_addrinfo **);
static int (*gni)(const void *, socklen_t, char *, socklen_t, char *, socklen_t, int);
static struct hostent *(*ghbn)(const char *);
static struct hostent *(*ghbn2)(const char *, int);
static struct hostent *(*ghba)(const void *, socklen_t, int);
static int (*query)(const char *, int, int, unsigned char *, int);
static int (*search)(const char *, int, int, unsigned char *, int);
static int (*nquery)(uint64_t, const char *, int, int, uint32_t);
static int (*nresult)(int, int *, uint8_t *, size_t);
static int *(*herrno)(void);

static void *need(const char *name) {
  void *f = lookup(name);
  if (!f) {
    fprintf(stderr, "hostnames: FAIL %s: not bound\n", name);
    failures++;
  }
  return f;
}

// "No such name" from each forward lookup.
static void refused(const char *name, const char *what) {
  struct a_addrinfo *list = NULL;
  check(gai(name, NULL, NULL, &list) == A_EAI_NONAME, "getaddrinfo", what);
  list = NULL;
  int (*on)(uint64_t, const char *, const char *, const void *, struct a_addrinfo **) = need("android_getaddrinfofornetwork");
  if (on) check(on(0, name, NULL, NULL, &list) == A_EAI_NONAME, "android_getaddrinfofornetwork", what);
  if (ghbn) {
    *herrno() = 0;
    check(!ghbn(name) && *herrno() == A_HOST_NOT_FOUND, "gethostbyname", what);
  }
  if (ghbn2) check(!ghbn2(name, A_AF_INET6), "gethostbyname2", what);
  unsigned char answer[4096];
  const char *called[] = {"res_query", "res_search"};
  int (*const f[])(const char *, int, int, unsigned char *, int) = {query, search};
  for (int i = 0; i < 2; i++) {
    if (!f[i]) continue;
    *herrno() = 0;
    check(f[i](name, ns_c_in, ns_t_a, answer, sizeof answer) == -1 && *herrno() == A_HOST_NOT_FOUND, called[i], what);
  }
  int rcode = -1, fd = nquery(0, name, ns_c_in, ns_t_a, 0);
  check(fd >= 0 && nresult(fd, &rcode, answer, sizeof answer) >= 12 && rcode == 3 && !answer[6] && !answer[7],
        "android_res_nquery", what);
}

int main(int argc, char **argv) {
  void *library = argc == 2 ? dlopen(argv[1], RTLD_NOW) : NULL;
  if (!library) {
    fprintf(stderr, "usage: hostnames LIBELFLOADER\n");
    return 2;
  }
  lookup = (void *(*)(const char *))dlsym(library, "bionic_lookup");
  gai = need("getaddrinfo");
  gni = need("getnameinfo");
  ghbn = need("gethostbyname");
  ghbn2 = need("gethostbyname2");
  ghba = need("gethostbyaddr");
  query = need("res_query");
  search = need("res_search");
  nquery = need("android_res_nquery");
  nresult = need("android_res_nresult");
  herrno = need("__get_h_errno");
  if (!gai || !gni || !nquery || !nresult || !herrno) return 1;

  char host[256] = "", brief[256] = "", name[600];
  gethostname(host, sizeof host - 1);
  FILE *scutil = popen("/usr/sbin/scutil --get LocalHostName", "r");
  if (scutil && fgets(brief, sizeof brief, scutil)) brief[strcspn(brief, "\n")] = 0;
  if (scutil) pclose(scutil);
  if (host[0] && strcasecmp(host, "localhost")) {
    refused(host, "the host name");
    snprintf(name, sizeof name, "%.*s", (int)strcspn(host, "."), host);
    refused(name, "the host name's first label");
  }
  if (brief[0]) {
    refused(brief, "the Bonjour name alone");
    snprintf(name, sizeof name, "%s.local", brief);
    refused(name, "the .local name");
    // Spellings the Mac's resolver normalizes to the .local name.
    static const char *const spelt[][2] = {
        {"\xef\xbd\x8c\xef\xbd\x8f\xef\xbd\x83\xef\xbd\x81\xef\xbd\x8c", "local in fullwidth"},
        {"lo\xc2\xad" "cal", "local with a soft hyphen"},
        {"lo\xe2\x80\x8b" "cal", "local with a zero width space"},
        {"lo\\194\\173cal", "local with a soft hyphen as \\DDD"},
        {"lo\\226\\128\\139cal", "local with a zero width space as \\DDD"},
    };
    for (size_t i = 0; i < sizeof spelt / sizeof *spelt; i++) {
      snprintf(name, sizeof name, "%s.%s", brief, spelt[i][0]);
      refused(name, spelt[i][1]);
    }
    // Unicode's other dots: refused like any name that is not ASCII.
    static const char *const dots[][2] = {
        {"\xe3\x80\x82", "an ideographic full stop"},
        {"\xef\xbc\x8e", "a fullwidth full stop"},
        {"\xef\xbd\xa1", "a halfwidth ideographic full stop"},
    };
    for (size_t i = 0; i < sizeof dots / sizeof *dots; i++) {
      snprintf(name, sizeof name, "%s%slocal", brief, dots[i][0]);
      refused(name, dots[i][1]);
    }
    struct __res_state st = {0};
    if (!res_ninit(&st)) {
      for (int i = 0; i < MAXDNSRCH && st.dnsrch[i]; i++) {
        snprintf(name, sizeof name, "%s.%s", brief, st.dnsrch[i]);
        refused(name, "the name under a search domain");
        snprintf(name, sizeof name, "%.1s\xc2\xad%s.%s", brief, brief + 1, st.dnsrch[i]);
        refused(name, "the name under a search domain, with a soft hyphen");
      }
      res_ndestroy(&st);
    }
  }

  // Nor a list of what is on this network (DNS-SD), however "local" is spelt.
  static const char *const browsed[] = {"_services._dns-sd._udp.lo\xc2\xad" "cal",
      "_services._dns-sd._udp.\xef\xbd\x8c\xef\xbd\x8f\xef\xbd\x83\xef\xbd\x81\xef\xbd\x8c"};
  for (size_t i = 0; i < 2; i++) {
    unsigned char answer[4096];
    int rcode = -1, fd = nquery(0, browsed[i], ns_c_in, ns_t_ptr, 0);
    check(fd >= 0 && nresult(fd, &rcode, answer, sizeof answer) >= 12 && rcode == 3 && !answer[6] && !answer[7],
          "android_res_nquery", "a DNS-SD browse under a respelt local");
    if (query) check(query(browsed[i], ns_c_in, ns_t_ptr, answer, sizeof answer) == -1, "res_query",
                     "a DNS-SD browse under a respelt local");
    if (search) check(search(browsed[i], ns_c_in, ns_t_ptr, answer, sizeof answer) == -1, "res_search",
                      "a DNS-SD browse under a respelt local");
  }
  // Nor a link-local reverse name, spelt so.
  {
    unsigned char answer[4096];
    int rcode = -1, fd = nquery(0, "1.0.254.169.in-addr.ar\xc2\xad" "pa", ns_c_in, ns_t_ptr, 0);
    check(fd >= 0 && nresult(fd, &rcode, answer, sizeof answer) >= 12 && rcode == 3 && !answer[6] && !answer[7],
          "android_res_nquery", "a reverse name with a soft hyphen");
  }

  // localhost over the resolver calls too.
  {
    unsigned char answer[4096];
    if (query) check(query("localhost", ns_c_in, ns_t_a, answer, sizeof answer) >= 12 && (answer[6] || answer[7]),
                     "res_query", "localhost");
    if (search) check(search("localhost", ns_c_in, ns_t_a, answer, sizeof answer) >= 12 && (answer[6] || answer[7]),
                      "res_search", "localhost");
  }

  // No reverse lookup of the Mac's addresses.
  struct ifaddrs *list = NULL;
  getifaddrs(&list);
  for (struct ifaddrs *i = list; i; i = i->ifa_next) {
    if (!i->ifa_addr || i->ifa_addr->sa_family != AF_INET) continue;
    const uint8_t *b = (const uint8_t *)&((struct sockaddr_in *)i->ifa_addr)->sin_addr;
    if (b[0] == 127) continue;
    struct a_sockaddr_in sa = {A_AF_INET, 0, {b[0], b[1], b[2], b[3]}, {0}};
    char got[1025];
    check(gni(&sa, sizeof sa, got, sizeof got, NULL, 0, NI_NAMEREQD) == A_EAI_NONAME, "getnameinfo", "a LAN address");
    if (ghba) {
      *herrno() = 0;
      check(!ghba(b, 4, A_AF_INET) && *herrno() == A_HOST_NOT_FOUND, "gethostbyaddr", "a LAN address");
    }
    snprintf(name, sizeof name, "%d.%d.%d.%d.in-addr.arpa", b[3], b[2], b[1], b[0]);
    unsigned char answer[4096];
    if (query) check(query(name, ns_c_in, ns_t_ptr, answer, sizeof answer) == -1, "res_query", "a LAN address's reverse name");
    if (search) check(search(name, ns_c_in, ns_t_ptr, answer, sizeof answer) == -1, "res_search", "a LAN address's reverse name");
  }
  if (list) freeifaddrs(list);

  // What is nobody's secret answers as before, with Android's family numbers.
  struct a_addrinfo *found = NULL;
  check(!gai("localhost", NULL, NULL, &found) && found, "getaddrinfo", "localhost");
  found = NULL;
  struct a_addrinfo canon = {.flags = AI_CANONNAME};
  int r = gai("broadcasthost", NULL, &canon, &found);
  check(!r && found && found->canon && !strchr(found->canon, '.'), "getaddrinfo", "a one-label /etc/hosts name");
  struct hostent *h;
  if (ghbn) {
    h = ghbn("localhost");
    check(h && h->h_addrtype == A_AF_INET && h->h_length == 4 && (uint8_t)h->h_addr_list[0][0] == 127, "gethostbyname",
          "localhost");
    h = ghbn("broadcasthost");
    check(h && !strcmp(h->h_name, "broadcasthost"), "gethostbyname", "a one-label /etc/hosts name");
  }
  if (ghbn2) {
    h = ghbn2("localhost", A_AF_INET6);
    check(h && h->h_addrtype == A_AF_INET6 && h->h_length == 16, "gethostbyname2", "localhost over IPv6");
  }
  if (ghba) {
    const uint8_t four[4] = {127, 0, 0, 1}, six[16] = {[15] = 1};
    h = ghba(four, 4, A_AF_INET);
    check(h && h->h_addrtype == A_AF_INET, "gethostbyaddr", "loopback");
    h = ghba(six, 16, A_AF_INET6);
    check(h && h->h_addrtype == A_AF_INET6, "gethostbyaddr", "IPv6 loopback");
  }
  void (*set)(int) = need("sethostent");
  struct hostent *(*next)(void) = need("gethostent");
  if (set && next) {
    set(1);
    h = next();
    check(h != NULL, "gethostent", "an entry");
  }
  if (failures) return 1;
  printf("hostnames: this Mac's names are refused by every native lookup\n");
  return 0;
}
