// The simulated device's network interfaces, as native code is told of them (bionic_ifaces.c). Addresses are the host's
// structs: bionic_net.c turns them into Android's.
#ifndef APKSIM_BIONIC_IFACES_H
#define APKSIM_BIONIC_IFACES_H
#include <ifaddrs.h>
#include <net/if.h>
#include <stddef.h>
#include <sys/socket.h>

void ifaces_to_host(struct sockaddr_storage *m);  // what the app gives a socket
void ifaces_local(struct sockaddr_storage *m);    // the address a socket is bound to
void ifaces_peer(struct sockaddr_storage *m);     // the other end's
int ifaces_own(const struct sockaddr_storage *m);
void ifaces_multicast(unsigned char *value, socklen_t len);  // IP_MULTICAST_IF's, in place

int ifaces_getifaddrs(struct ifaddrs **out);  // each address has a sockaddr_storage behind it; the flags are Android's
void ifaces_freeifaddrs(struct ifaddrs *a);
unsigned ifaces_nametoindex(const char *name);
char *ifaces_indextoname(unsigned index, char *name);
struct if_nameindex *ifaces_nameindex(void);
void ifaces_freenameindex(struct if_nameindex *list);
unsigned ifaces_flags(const char *name);
int ifaces_mtu(const char *name);
#endif
