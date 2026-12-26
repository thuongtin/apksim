// The Mac's names and addresses, kept from the app. The Mac's resolver (mDNSResponder) answers more than the simulated
// device's network may tell: a .local name, or a link-local reverse one, goes to multicast DNS, where the Mac and its own
// services answer with its name and addresses; so do its host name, bare or under one of its search domains, and the
// reverse name of an address that is the Mac's or the app's own. All of these are "no such name", asked of nobody. The
// device's network has no search domain, so a name of one label is asked as it is (with the dot that says so).
#include "bionic_names.h"

#include <SystemConfiguration/SystemConfiguration.h>
#include <arpa/inet.h>
#include <arpa/nameser.h>
#include <ifaddrs.h>
#include <netinet/in.h>
#include <resolv.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>
#include <unistd.h>

#include "bionic_ifaces.h"

#ifndef RESOLV_CONF
#define RESOLV_CONF _PATH_RESCONF  // dnsfallback.c puts its own here
#endif

// Bonjour's name of this Mac, which its host name need not be (a DHCP server can give it another). macOS changes it when
// another machine claims it, so it is read each time it can matter (about 160 us, measured, macOS 27).
static void read_local_host_name(char *out, size_t size) {
  out[0] = 0;
  CFStringRef name = SCDynamicStoreCopyLocalHostName(NULL);
  if (!name) return;
  if (!CFStringGetCString(name, out, (CFIndex)size, kCFStringEncodingUTF8)) out[0] = 0;
  CFRelease(name);
}

// The Mac's resolver normalizes a name before it asks: fullwidth letters become ASCII ones, a soft hyphen or a zero width
// space goes. A device's resolver does not, and has no address for a name with such bytes (Android's refuses the answer:
// res_hnok in DnsResolver's getaddrinfo.cpp), so none is asked for, rather than guessing at the Mac's normalizing.
static int ascii(const uint8_t *bytes, size_t n) {
  for (size_t i = 0; i < n; i++) {
    if (bytes[i] >= 0x80) return 0;
  }
  return 1;
}

// A name in wire form, as its labels.
typedef struct {
  uint8_t wire[NS_MAXCDNAME];
  const uint8_t *label[128];
  int n;
} Labels;

static int labels(const char *name, Labels *out) {
  out->n = 0;
  if (dn_comp(name, out->wire, sizeof out->wire, NULL, NULL) < 0) return 0;  // no resolver can send it either
  for (const uint8_t *p = out->wire; *p && out->n < 128; p += *p + 1) out->label[out->n++] = p;
  return 1;
}

static int label_is(const uint8_t *label, const char *word) {
  return label[0] == strlen(word) && !strncasecmp((const char *)label + 1, word, label[0]);
}

static int same_label(const uint8_t *a, const uint8_t *b) {
  return a[0] == b[0] && !strncasecmp((const char *)a + 1, (const char *)b + 1, a[0]);
}

// Whether name's labels from `at` on are exactly `domain`'s from `from` on.
static int ends_in(const Labels *name, int at, const Labels *domain, int from) {
  if (name->n - at != domain->n - from) return 0;
  for (int i = 0; i < domain->n - from; i++) {
    if (!same_label(name->label[at + i], domain->label[from + i])) return 0;
  }
  return 1;
}

// The search domains, from resolv.conf: res_ninit asks configd for them, which takes over 100 us and leaves every later
// getaddrinfo of the process slower (measured, macOS 27).
static int search_domain(const Labels *name, int at) {
  FILE *f = fopen(RESOLV_CONF, "re");
  if (!f) return 0;
  int found = 0;
  char line[2048];
  Labels domain;
  while (!found && fgets(line, sizeof line, f)) {
    char *rest = line, *word = strsep(&rest, " \t\n");
    if (strcmp(word, "search") && strcmp(word, "domain")) continue;
    while (!found && (word = strsep(&rest, " \t\n"))) {
      found = word[0] && labels(word, &domain) && domain.n && ends_in(name, at, &domain, 0);
    }
  }
  fclose(f);
  return found;
}

// Whether what follows name's label `at` leaves it naming a host of this network: nothing, a search domain, or the rest
// of the Mac's own host name.
static int here(const Labels *name, int at, const Labels *mine) {
  if (at == 0 && name->n == 1) return 1;
  if (at + 1 == name->n) return 0;  // a top-level domain that happens to be spelt like the Mac
  return (mine->n > 1 && ends_in(name, at + 1, mine, 1)) || search_domain(name, at + 1);
}

// The Mac's host name, as `name` or under it (_service._tcp.HOST.DOMAIN): its first label `here`. Any other name under a
// search domain is somebody else's server.
static int hosts_name(const Labels *name, const Labels *mine, const char *first) {
  Labels word;
  if (!labels(first, &word) || !word.n || label_is(word.label[0], "localhost")) return 0;
  for (int i = 0; i < name->n; i++) {
    if (same_label(name->label[i], word.label[0]) && here(name, i, mine)) return 1;
  }
  return 0;
}

// Whether any label of `name` could be a host of this network, whatever it is called.
static int could_name_a_host(const Labels *name, const Labels *mine) {
  if (name->n == 1) return !label_is(name->label[0], "localhost");
  for (int i = 0; i < name->n; i++) {
    if (here(name, i, mine)) return 1;
  }
  return 0;
}

// Whether the Mac has this address now: ifaces_own knows the ones of its last snapshot only.
static int mac_has(const struct sockaddr_storage *m) {
  struct ifaddrs *list = NULL;
  if (getifaddrs(&list)) return 0;
  int found = 0;
  for (struct ifaddrs *i = list; i && !found; i = i->ifa_next) {
    if (!i->ifa_addr || i->ifa_addr->sa_family != m->ss_family) continue;
    if (m->ss_family == AF_INET) {
      found = !memcmp(&((struct sockaddr_in *)i->ifa_addr)->sin_addr, &((const struct sockaddr_in *)m)->sin_addr, 4);
    } else {
      found = !memcmp(&((struct sockaddr_in6 *)i->ifa_addr)->sin6_addr, &((const struct sockaddr_in6 *)m)->sin6_addr, 16);
    }
  }
  freeifaddrs(list);
  return found;
}

int names_private_address(const struct sockaddr_storage *given) {
  struct sockaddr_storage m = *given;
  if (m.ss_family == AF_INET6 && IN6_IS_ADDR_V4MAPPED(&((struct sockaddr_in6 *)&m)->sin6_addr)) {
    struct in_addr four;
    memcpy(&four, &((struct sockaddr_in6 *)&m)->sin6_addr.s6_addr[12], 4);
    memset(&m, 0, sizeof m);
    m.ss_family = AF_INET;
    ((struct sockaddr_in *)&m)->sin_addr = four;
  }
  if (m.ss_family == AF_INET) {
    uint32_t a = ntohl(((struct sockaddr_in *)&m)->sin_addr.s_addr);
    if (a >> 24 == 127) return 0;  // loopback is not the Mac's in this sense (ifaces_own says so too)
    if (a >> 16 == 0xa9fe) return 1;
  } else if (m.ss_family == AF_INET6) {
    const struct in6_addr *a = &((struct sockaddr_in6 *)&m)->sin6_addr;
    if (IN6_IS_ADDR_LOOPBACK(a)) return 0;
    if (IN6_IS_ADDR_LINKLOCAL(a)) return 1;
  } else {
    return 0;
  }
  return ifaces_own(&m) || mac_has(&m);
}

// 4.3.2.1.in-addr.arpa and its ip6.arpa likes, and the link-local zones.
static int private_reverse(const Labels *name) {
  const uint8_t *const *l = name->label;
  int n = name->n;
  if (n < 3 || !label_is(l[n - 1], "arpa")) return 0;
  int v6 = label_is(l[n - 2], "ip6");
  if (!v6 && !label_is(l[n - 2], "in-addr")) return 0;
  if (!v6 && n >= 4 && label_is(l[n - 3], "169") && label_is(l[n - 4], "254")) return 1;
  if (v6 && n >= 5 && label_is(l[n - 3], "f") && label_is(l[n - 4], "e") && l[n - 5][0] == 1 &&
      strchr("89abAB", l[n - 5][1])) {
    return 1;
  }
  if (n != (v6 ? 34 : 6)) return 0;
  struct sockaddr_storage m = {0};
  uint8_t *at;
  if (v6) {
    m.ss_family = AF_INET6;
    at = (uint8_t *)&((struct sockaddr_in6 *)&m)->sin6_addr;
  } else {
    m.ss_family = AF_INET;
    at = (uint8_t *)&((struct sockaddr_in *)&m)->sin_addr;
  }
  for (int i = 0; i < n - 2; i++) {  // least significant first: bytes (IPv4) or nibbles (IPv6)
    char digits[4] = "", *end;
    if (l[i][0] > (v6 ? 1 : 3)) return 0;
    memcpy(digits, l[i] + 1, l[i][0]);
    long v = strtol(digits, &end, v6 ? 16 : 10);
    if (*end || end == digits || v < 0 || v > (v6 ? 15 : 255)) return 0;
    if (v6) at[15 - i / 2] |= (uint8_t)(v << (i % 2 ? 4 : 0));
    else at[3 - i] = (uint8_t)v;
  }
  return names_private_address(&m);
}

int names_literal(const char *name) {
  struct in_addr four;
  return strchr(name, ':') != NULL || inet_aton(name, &four);  // inet_aton: 127.1 and 2130706433 too
}

int names_private(const char *name) {
  Labels l;
  if (!name) return 0;
  if (!ascii((const uint8_t *)name, strlen(name))) return 1;
  if (names_literal(name)) return 0;
  if (!labels(name, &l)) return 1;  // not one a device could send; what the Mac would make of it is not known
  for (int i = 0; i < l.n; i++) {
    if (!ascii(l.label[i] + 1, l.label[i][0])) return 1;  // written as \DDD
  }
  if (!l.n) return 0;
  if (label_is(l.label[l.n - 1], "local") || private_reverse(&l)) return 1;
  char host[NS_MAXCDNAME] = "";
  if (gethostname(host, sizeof host - 1)) host[0] = 0;
  Labels mine;
  if (!labels(host, &mine)) mine.n = 0;
  if (hosts_name(&l, &mine, host)) return 1;
  // Only for a name Bonjour's could matter to, which an Internet server's is not: reading it asks configd.
  if (!could_name_a_host(&l, &mine)) return 0;
  char bonjour[NS_MAXCDNAME];
  read_local_host_name(bonjour, sizeof bonjour);
  return hosts_name(&l, &mine, bonjour);
}

const char *names_asked(const char *name, char *buffer, size_t size) {
  if (!name || !name[0] || strchr(name, '.') || names_literal(name) || !strcasecmp(name, "localhost")) return name;
  return (size_t)snprintf(buffer, size, "%s.", name) < size ? buffer : name;
}

int apksim_private_name(const char *name) {
  if (!names_private(name)) return 0;
  char host[NS_MAXCDNAME] = "";
  return !gethostname(host, sizeof host - 1) && !strcasecmp(name, host) ? 2 : 1;
}
