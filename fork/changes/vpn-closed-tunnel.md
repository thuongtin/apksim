# A closed VPN descriptor takes the tunnel's DNS and policy rules with it

- PR: #147 on thuongtin/apksim
- Why: on Linux an app can end its VPN by closing the descriptor `establish()` gave and keeping its service. The kernel
  removes the interface, but upstream's `LinuxVpn` left `/etc/resolv.conf` on the VPN's DNS servers and the policy rules
  in place until the service was destroyed or the process ended.
- Behavior to keep:
  - When the tunnel's interface is gone, however its last descriptor was closed (also after `detachFd`), its DNS servers
    and policy rules are removed.
  - A later tunnel is not torn down by an earlier one's watcher.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/LinuxVpn.java`: `watch`, `watchTunnelLocked`, the `tunnel` count
    - `scripts/check-linux-vpn.sh`: the watcher's cases
    - `docs/internals/network.md`
  - New files of the fork: none
- Proof:
  `scripts/check-linux-vpn.sh`. The real tunnel's case runs only in a Linux container with `CAP_NET_ADMIN` and
  `/dev/net/tun`.
- On upstream sync: drop it when upstream restores DNS and rules on a closed descriptor and the check's cases pass.
- Depends on: none.
