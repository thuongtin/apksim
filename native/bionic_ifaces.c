// The simulated device's network interfaces for the app's native code: wlan0 and the rest of dev.apksim.VirtualNetwork,
// with their made-up addresses, not the Mac's en1, utun3 and bridge100. The same as ConnectivityManager and java.net tell
// the app (DeviceNet), because libwebrtc drops an interface that Java does not name. Sockets are the Mac's: an address of
// the app's own is replaced by the interface's real one where a socket takes it (ifaces_to_host) and back where one gives
// it (ifaces_local, ifaces_peer). docs/internals/network.md "The virtual network".
#include "bionic_ifaces.h"

#include <arpa/inet.h>
#include <errno.h>
#include <netinet/in.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

void bionic_set_errno(int host);

enum { LOOPBACK, WIFI, TUNNEL, CELLULAR };  // VirtualNetwork.Kind
enum { A_IFF_UP = 1, A_IFF_BROADCAST = 2, A_IFF_LOOPBACK = 8, A_IFF_POINTOPOINT = 0x10, A_IFF_RUNNING = 0x40, A_IFF_NOARP = 0x80, A_IFF_MULTICAST = 0x1000 };

typedef struct { unsigned char b[16]; } Addr;  // IPv4 as ::ffff:a.b.c.d; zeros for none

// VirtualNetwork.rows() writes these.
typedef struct {
  char name[16], host[16];
  Addr address, link_local, global, dns;
  int32_t index, host_index, kind, prefix, primary, up;
} Row;
_Static_assert(sizeof(Row) == 120, "VirtualNetwork.rows");

typedef struct { Addr address; int row; } HostAddr;  // one of the Mac's own, and the interface that stands for it

typedef struct {
  int rows, hosts;
  Row *row;
  HostAddr *host;
  Addr name_server;
} Net;

// Replaced whole and never freed: a socket call on another thread may be reading the old one, and there are few.
static _Atomic(Net *) current;
static pthread_mutex_t replacing = PTHREAD_MUTEX_INITIALIZER;
static atomic_int real_dns;  // the app sent to the Mac's name server by its real address: its answers keep it

// Before Java has said anything, loopback alone.
static Row lo_row = {.name = "lo", .host = "lo0", .address = {{[10] = 255, [11] = 255, [12] = 127, [15] = 1}}, .index = 1, .host_index = 1, .kind = LOOPBACK, .prefix = 8, .up = 1};
static Net lo_only = {.rows = 1, .row = &lo_row};

static const Net *net(void) {
  Net *n = atomic_load(&current);
  return n ? n : &lo_only;
}

static int same(const Addr *a, const Addr *b) { return !memcmp(a, b, sizeof *a); }
static int none(const Addr *a) {
  static const Addr zero;
  return same(a, &zero);
}
static int is_v4(const Addr *a) { return IN6_IS_ADDR_V4MAPPED((const struct in6_addr *)a); }
static int is_link_local(const Addr *a) { return a->b[0] == 0xfe && (a->b[1] & 0xc0) == 0x80; }
static Addr any_of(const Addr *a) {
  Addr any = {{0}};
  if (is_v4(a)) any.b[10] = any.b[11] = 0xff;
  return any;
}

// The address in a socket address, with IPv4 mapped and without the interface macOS writes into a link-local one's
// bytes 2-3. 0 when it is not an internet address.
static int get(const struct sockaddr *s, Addr *a) {
  memset(a, 0, sizeof *a);
  if (s->sa_family == AF_INET) {
    a->b[10] = a->b[11] = 0xff;
    memcpy(a->b + 12, &((const struct sockaddr_in *)s)->sin_addr, 4);
    return 1;
  }
  if (s->sa_family != AF_INET6) return 0;
  memcpy(a, &((const struct sockaddr_in6 *)s)->sin6_addr, 16);
  if (is_link_local(a)) a->b[2] = a->b[3] = 0;
  return 1;
}

static void put(struct sockaddr_storage *m, const Addr *a) {
  if (m->ss_family == AF_INET6) memcpy(&((struct sockaddr_in6 *)m)->sin6_addr, a, 16);
  else if (is_v4(a)) memcpy(&((struct sockaddr_in *)m)->sin_addr, a->b + 12, 4);
}

static int port(const struct sockaddr_storage *m) {
  return ntohs(m->ss_family == AF_INET ? ((const struct sockaddr_in *)m)->sin_port : ((const struct sockaddr_in6 *)m)->sin6_port);
}

// Loopback, the wildcard and multicast mean the same on both sides.
static int everywhere(const Addr *a) {
  if (is_v4(a)) return a->b[12] == 127 || a->b[12] >> 4 == 14 || !memcmp(a->b + 12, "\0\0\0", 4);
  return a->b[0] == 0xff || IN6_IS_ADDR_LOOPBACK((const struct in6_addr *)a) || none(a);
}

static const Row *row_of(const Net *n, const Addr *a) {
  for (int i = 0; i < n->rows; i++) {
    const Row *r = &n->row[i];
    if (same(a, &r->address) || (!none(&r->link_local) && same(a, &r->link_local)) || (!none(&r->global) && same(a, &r->global))) return r;
  }
  return NULL;
}

static const Row *primary(const Net *n) {
  for (int i = 0; i < n->rows; i++) if (n->row[i].primary) return &n->row[i];
  return &n->row[0];
}

// Every address the Mac has now. A tunnel's belong to its tunN, all others (a bridge's too) to the default network.
static void read_hosts(Net *n) {
  struct ifaddrs *list = NULL;
  n->hosts = 0;
  n->host = NULL;
  if (getifaddrs(&list)) return;
  int most = 0;
  for (struct ifaddrs *i = list; i; i = i->ifa_next) most++;
  n->host = calloc((size_t)most + 1, sizeof *n->host);
  for (struct ifaddrs *i = list; i && n->host; i = i->ifa_next) {
    HostAddr *h = &n->host[n->hosts];
    if (!i->ifa_addr || !get(i->ifa_addr, &h->address) || everywhere(&h->address)) continue;
    h->row = -1;
    for (int r = 0; r < n->rows; r++) if (n->row[r].kind == TUNNEL && !strcmp(n->row[r].host, i->ifa_name)) h->row = r;
    n->hosts++;
  }
  freeifaddrs(list);
}

// The interfaces and the Mac's name server, from VirtualNetwork whenever they change.
void ifaces_set(const void *rows, size_t size, const unsigned char name_server[16]) {
  Net *n = calloc(1, sizeof *n);
  Row *copy = malloc(size + 1);
  if (!n || !copy || size < sizeof(Row)) {
    free(n);
    free(copy);
    return;
  }
  memcpy(copy, rows, size);
  n->row = copy;
  n->rows = (int)(size / sizeof(Row));
  memcpy(&n->name_server, name_server, 16);
  pthread_mutex_lock(&replacing);
  read_hosts(n);
  atomic_store(&current, n);
  pthread_mutex_unlock(&replacing);
}

// The Mac has changed networks since: its addresses are read again.
static const Net *reread(void) {
  pthread_mutex_lock(&replacing);
  Net *n = malloc(sizeof *n);
  if (n) {
    *n = *net();
    read_hosts(n);
    atomic_store(&current, n);
  }
  pthread_mutex_unlock(&replacing);
  return net();
}

static const HostAddr *host_of(const Net *n, const Addr *a) {
  for (int i = 0; i < n->hosts; i++) if (same(a, &n->host[i].address)) return &n->host[i];
  return NULL;
}

// The real address behind `shown` as the interface has it now, or the wildcard when it has none.
static Addr behind(const Row *r, const Addr *shown) {
  Addr found = any_of(shown);
  struct ifaddrs *list = NULL;
  if (getifaddrs(&list)) return found;
  for (struct ifaddrs *i = list; i; i = i->ifa_next) {
    Addr a;
    if (!i->ifa_addr || strcmp(i->ifa_name, r->host) || !get(i->ifa_addr, &a)) continue;
    if (is_v4(&a) != is_v4(shown) || is_link_local(&a) != is_link_local(shown)) continue;
    found = a;
    break;
  }
  freeifaddrs(list);
  return found;
}

// A question to the virtual name server goes to the Mac's, which may be a resolver on loopback.
static void ask(const Net *n, struct sockaddr_storage *m, const Addr *a) {
  if (port(m) != 53 || none(&n->name_server)) return;
  if (same(a, &n->name_server)) atomic_store(&real_dns, 1);
  for (int i = 0; i < n->rows; i++) {
    if (!none(&n->row[i].dns) && same(a, &n->row[i].dns)) {
      put(m, &n->name_server);
      return;
    }
  }
}

void ifaces_to_host(struct sockaddr_storage *m) {
  Addr a;
  if (!get((struct sockaddr *)m, &a)) return;
  const Net *n = net();
  if (everywhere(&a)) {
    ask(n, m, &a);
    return;
  }
  if (m->ss_family == AF_INET6) {
    struct sockaddr_in6 *six = (struct sockaddr_in6 *)m;
    for (int i = 0; i < n->rows; i++) {
      if (six->sin6_scope_id && six->sin6_scope_id == (uint32_t)n->row[i].index) {
        six->sin6_scope_id = (uint32_t)n->row[i].host_index;
        break;
      }
    }
  }
  const Row *r = row_of(n, &a);
  if (r) {
    a = behind(r, &a);
    put(m, &a);
    return;
  }
  ask(n, m, &a);
}

static void show(const Net *n, const HostAddr *h, struct sockaddr_storage *m, const Addr *a) {
  const Row *r = h && h->row >= 0 ? &n->row[h->row] : primary(n);
  Addr shown = r->address;
  if (!is_v4(a)) {
    shown = is_link_local(a) || none(&r->global) ? r->link_local : r->global;  // none: mobile data and VPNs are IPv4
    struct sockaddr_in6 *six = (struct sockaddr_in6 *)m;
    six->sin6_scope_id = is_link_local(&shown) ? (uint32_t)r->index : 0;
  }
  put(m, &shown);
}

void ifaces_local(struct sockaddr_storage *m) {
  Addr a;
  if (!get((struct sockaddr *)m, &a) || everywhere(&a)) return;
  const Net *n = net();
  const HostAddr *h = host_of(n, &a);
  if (!h) h = host_of(n = reread(), &a);
  show(n, h, m, &a);
}

void ifaces_peer(struct sockaddr_storage *m) {
  Addr a;
  if (!get((struct sockaddr *)m, &a)) return;
  const Net *n = net();
  if (port(m) == 53 && !none(&n->name_server) && !atomic_load(&real_dns) && same(&a, &n->name_server) && !none(&primary(n)->dns)) {
    put(m, &primary(n)->dns);
    return;
  }
  if (everywhere(&a)) return;
  const HostAddr *h = host_of(n, &a);
  if (h) show(n, h, m, &a);
}

int ifaces_own(const struct sockaddr_storage *m) {
  Addr a;
  if (!get((const struct sockaddr *)m, &a) || everywhere(&a)) return 0;
  const Net *n = net();
  if (row_of(n, &a) || host_of(n, &a)) return 1;
  for (int i = 0; i < n->rows; i++) if (same(&a, &n->row[i].dns)) return 1;
  return 0;
}

// An in_addr; or an ip_mreqn, whose interface comes second, then its index, which is asked before the address.
void ifaces_multicast(unsigned char *value, socklen_t len) {
  if (len != 4 && len != 8 && len != 12) return;
  struct sockaddr_storage m = {.ss_family = AF_INET};
  struct sockaddr_in *four = (struct sockaddr_in *)&m;
  unsigned char *at = len == 4 ? value : value + 4;
  memcpy(&four->sin_addr, at, 4);
  ifaces_to_host(&m);
  memcpy(at, &four->sin_addr, 4);
  if (len != 12) return;
  int32_t index;
  memcpy(&index, value + 8, 4);
  const Net *n = net();
  for (int i = 0; i < n->rows; i++) {
    if (index && index == n->row[i].index) {
      memcpy(value + 8, &n->row[i].host_index, 4);
      return;
    }
  }
}

// ---------------------------------------------------------------- asked by name

static const Row *up_named(const Net *n, const char *name) {
  for (int i = 0; name && i < n->rows; i++) if (n->row[i].up && !strcmp(n->row[i].name, name)) return &n->row[i];
  return NULL;
}

static unsigned flags_of(const Row *r) {
  switch (r->kind) {
    case LOOPBACK: return A_IFF_UP | A_IFF_RUNNING | A_IFF_LOOPBACK;
    case WIFI: return A_IFF_UP | A_IFF_RUNNING | A_IFF_BROADCAST | A_IFF_MULTICAST;
    case TUNNEL: return A_IFF_UP | A_IFF_RUNNING | A_IFF_POINTOPOINT | A_IFF_NOARP;
    default: return A_IFF_UP | A_IFF_RUNNING | A_IFF_NOARP;
  }
}

unsigned ifaces_flags(const char *name) {
  const Row *r = up_named(net(), name);
  return r ? flags_of(r) : 0;
}

int ifaces_mtu(const char *name) {
  const Row *r = up_named(net(), name);
  return r && r->kind == LOOPBACK ? 65536 : 1500;
}

unsigned ifaces_nametoindex(const char *name) {
  const Row *r = up_named(net(), name);
  if (r) return (unsigned)r->index;
  bionic_set_errno(ENODEV);
  return 0;
}

char *ifaces_indextoname(unsigned index, char *name) {
  const Net *n = net();
  for (int i = 0; i < n->rows; i++) {
    if (n->row[i].up && n->row[i].index == (int32_t)index) return strcpy(name, n->row[i].name);
  }
  bionic_set_errno(ENXIO);
  return NULL;
}

const char *ifaces_numbered(const char *node, char *buffer, size_t size) {
  const char *zone = node ? strchr(node, '%') : NULL;
  const Row *r = zone ? up_named(net(), zone + 1) : NULL;
  if (!r) return node;
  int n = snprintf(buffer, size, "%.*s%%%d", (int)(zone - node), node, r->index);
  return n > 0 && (size_t)n < size ? buffer : node;
}

int ifaces_name_scope(const struct sockaddr_storage *m, char *host, size_t size) {
  char *zone = m->ss_family == AF_INET6 && host && size ? strchr(host, '%') : NULL;
  if (!zone) return 1;
  uint32_t scope = ((const struct sockaddr_in6 *)m)->sin6_scope_id;
  char number[16];
  snprintf(number, sizeof number, "%u", scope);
  const char *name = number;
  const Net *n = net();
  for (int i = 0; i < n->rows; i++) if (n->row[i].up && (uint32_t)n->row[i].index == scope) name = n->row[i].name;
  size_t left = size - (size_t)(zone + 1 - host);
  return (size_t)snprintf(zone + 1, left, "%s", name) < left;
}

struct if_nameindex *ifaces_nameindex(void) {
  const Net *n = net();
  struct if_nameindex *list = calloc((size_t)n->rows + 1, sizeof *list);
  for (int i = 0, k = 0; list && i < n->rows; i++) {
    if (!n->row[i].up) continue;
    list[k].if_index = (unsigned)n->row[i].index;
    list[k++].if_name = strdup(n->row[i].name);
  }
  return list;
}

void ifaces_freenameindex(struct if_nameindex *list) {
  for (struct if_nameindex *i = list; i && i->if_name; i++) free(i->if_name);
  free(list);
}

// Each entry is one block, with its name and addresses behind it. No link-layer ones (AF_PACKET): their address is
// hidden from apps since Android 11.
typedef struct { struct ifaddrs a; struct sockaddr_storage addr[3]; char name[IFNAMSIZ]; } IfEntry;

static void fill(struct sockaddr_storage *m, const Addr *a) {
  m->ss_family = is_v4(a) ? AF_INET : AF_INET6;
  m->ss_len = is_v4(a) ? sizeof(struct sockaddr_in) : sizeof(struct sockaddr_in6);
  put(m, a);
}

static struct ifaddrs **add(struct ifaddrs **tail, const Row *r, const Addr *a, int prefix) {
  IfEntry *e = none(a) ? NULL : calloc(1, sizeof *e);
  if (!e) return tail;
  strlcpy(e->name, r->name, sizeof e->name);
  e->a.ifa_name = e->name;
  e->a.ifa_flags = flags_of(r);
  int v4 = is_v4(a), first = v4 ? 12 : 0;
  Addr mask = any_of(a), broadcast = *a;
  for (int i = 0; i < (v4 ? 32 : 128); i++) {
    unsigned char bit = (unsigned char)(0x80 >> i % 8);
    if (i < prefix) mask.b[first + i / 8] |= bit;
    else broadcast.b[first + i / 8] |= bit;
  }
  fill(&e->addr[0], a);
  if (is_link_local(a)) ((struct sockaddr_in6 *)&e->addr[0])->sin6_scope_id = (uint32_t)r->index;
  e->a.ifa_addr = (struct sockaddr *)&e->addr[0];
  fill(&e->addr[1], &mask);
  if (!v4) e->addr[1].ss_family = AF_INET6;
  e->a.ifa_netmask = (struct sockaddr *)&e->addr[1];
  if (v4 && r->kind == WIFI) {
    fill(&e->addr[2], &broadcast);
    e->a.ifa_dstaddr = (struct sockaddr *)&e->addr[2];
  }
  *tail = &e->a;
  return &e->a.ifa_next;
}

int ifaces_getifaddrs(struct ifaddrs **out) {
  const Net *n = net();
  struct ifaddrs **tail = out;
  *out = NULL;
  for (int i = 0; i < n->rows; i++) {
    const Row *r = &n->row[i];
    if (!r->up) continue;
    tail = add(tail, r, &r->address, r->prefix);
    static const Addr one = {{[15] = 1}};
    if (r->kind == LOOPBACK) tail = add(tail, r, &one, 128);
    tail = add(tail, r, &r->global, 64);
    tail = add(tail, r, &r->link_local, 64);
  }
  return 0;
}

void ifaces_freeifaddrs(struct ifaddrs *a) {
  while (a) {
    struct ifaddrs *next = a->ifa_next;
    free(a);
    a = next;
  }
}
