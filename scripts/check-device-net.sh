#!/bin/bash
# Checks what an app is told of its network on hosts other than this one (dev.apksim.DeviceNetCheck, and on a Mac the same
# of native/bionic_ifaces.c): a host whose resolver is on loopback or IPv6, whose answers come from the virtual name server, and
# Linux, whose one interface stands for Wi-Fi and mobile data. Exits 1 if any check fails. Needs work/apksim.jar
# (scripts/build.sh).
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"
CP="$ROOT/work/apksim.jar:$(ls "$ROOT"/work/runtime/lib/*.jar | tr '\n' ':')"
"$JDK/bin/java" --add-opens=java.base/java.net=ALL-UNNAMED -cp "$CP" dev.apksim.DeviceNetCheck
[[ "$(uname -s)" == Darwin ]] || exit 0  # the image's native code asks the kernel
DIR="$(mktemp -d)"
trap 'rm -rf "$DIR"' EXIT
cat > "$DIR/check.c" <<'C'
#include "bionic_ifaces.c"
#include <stdio.h>
void bionic_set_errno(int host) { (void)host; }

static int failures;
static struct sockaddr_storage at(const char *ip, int port) {
  struct sockaddr_storage m = {.ss_family = AF_INET};
  ((struct sockaddr_in *)&m)->sin_port = htons(port);
  inet_pton(AF_INET, ip, &((struct sockaddr_in *)&m)->sin_addr);
  return m;
}
static void check(const char *what, void (*f)(struct sockaddr_storage *), const char *ip, int port, const char *want) {
  struct sockaddr_storage m = at(ip, port);
  char got[INET_ADDRSTRLEN];
  f(&m);
  inet_ntop(AF_INET, &((struct sockaddr_in *)&m)->sin_addr, got, sizeof got);
  if (strcmp(got, want)) failures++, printf("FAIL native: %s: expected %s, got %s\n", what, want, got);
}
static Addr mapped(const char *ip) {
  struct sockaddr_storage m = at(ip, 0);
  Addr a;
  get((struct sockaddr *)&m, &a);
  return a;
}

static void check_six(const char *what, void (*f)(struct sockaddr_storage *), const char *ip, const char *want) {
  struct sockaddr_storage m = {.ss_family = AF_INET6};
  struct sockaddr_in6 *six = (struct sockaddr_in6 *)&m;
  char got[INET6_ADDRSTRLEN];
  six->sin6_port = htons(53);
  inet_pton(AF_INET6, ip, &six->sin6_addr);
  f(&m);
  inet_ntop(AF_INET6, &six->sin6_addr, got, sizeof got);
  if (strcmp(got, want)) failures++, printf("FAIL native: %s: expected %s, got %s\n", what, want, got);
}

int main(void) {
  Row wlan = {.name = "wlan0", .host = "none", .address = mapped("192.0.2.20"), .dns = mapped("192.0.2.1"), .index = 20, .kind = WIFI, .prefix = 24, .primary = 1, .up = 1};
  Addr resolver = mapped("127.0.0.1");
  ifaces_set(&wlan, sizeof wlan, resolver.b);
  check("a question goes to the resolver on loopback", ifaces_to_host, "192.0.2.1", 53, "127.0.0.1");
  check("its answer is the virtual server's", ifaces_peer, "127.0.0.1", 53, "192.0.2.1");
  check("another port of loopback is loopback", ifaces_peer, "127.0.0.1", 5353, "127.0.0.1");
  check("asked by its own address", ifaces_to_host, "127.0.0.1", 53, "127.0.0.1");
  check("it answers by that", ifaces_peer, "127.0.0.1", 53, "127.0.0.1");
  char buffer[64];
  const char *numbered = ifaces_numbered("fe80::1%wlan0", buffer, sizeof buffer);
  if (strcmp(numbered, "fe80::1%20")) failures++, printf("FAIL native: a scope that names wlan0: got %s\n", numbered);
  if (strcmp(ifaces_numbered("example.com", buffer, sizeof buffer), "example.com")) failures++, puts("FAIL native: a name with no scope");
  struct sockaddr_storage peer = {.ss_family = AF_INET6};
  ((struct sockaddr_in6 *)&peer)->sin6_scope_id = 20;
  char host[16] = "fe80::1%en1", tight[12] = "fe80::1%en1";
  if (!ifaces_name_scope(&peer, host, sizeof host) || strcmp(host, "fe80::1%wlan0")) failures++, printf("FAIL native: the name of a scope: got %s\n", host);
  if (ifaces_name_scope(&peer, tight, sizeof tight)) failures++, puts("FAIL native: the name of a scope does not fit");
  atomic_store(&real_dns, 0);
  inet_pton(AF_INET6, "fd01::1", &wlan.dns);
  inet_pton(AF_INET6, "2001:db8::53", &resolver);
  ifaces_set(&wlan, sizeof wlan, resolver.b);
  check_six("a question goes to an IPv6 resolver", ifaces_to_host, "fd01::1", "2001:db8::53");
  check_six("its answer is the virtual server's", ifaces_peer, "2001:db8::53", "fd01::1");
  if (!failures) puts("device network check, native: ok");
  return failures > 0;
}
C
cc -O1 -Wall -Wno-unused-function -I"$ROOT/native" -o "$DIR/check" "$DIR/check.c"
"$DIR/check"
