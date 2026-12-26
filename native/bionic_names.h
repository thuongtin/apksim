// Which names and addresses are this Mac's own, and so not an app's to look up (bionic_names.c): the one rule every
// lookup follows, native code's (bionic_net.c) and Java's (net/HostNames).
#ifndef APKSIM_BIONIC_NAMES_H
#define APKSIM_BIONIC_NAMES_H
#include <stddef.h>
#include <sys/socket.h>

int names_private(const char *name);                             // answer "no such name" without asking anyone
int names_private_address(const struct sockaddr_storage *m);     // no reverse lookup of it
const char *names_asked(const char *name, char *buffer, size_t size);  // as the Mac is asked: no search domain added
int names_literal(const char *name);                             // an address written out, not a name
// names_private, for Java: 2 for the host name itself (gethostname(), which InetAddress.getLocalHost() looks up).
int apksim_private_name(const char *name);
#endif
