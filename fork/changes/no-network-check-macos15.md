# The --no-network check holds on macOS 15

- PR: #122, on thuongtin/apksim
- Why: on GitHub's macOS 15 runners `check-no-network.sh` failed with the Mac's own name resolving under
  `--no-network`. `/etc/hosts` there lists that name, so the answer never left the Mac: with the network denied
  macOS 15.8.3 sent no packet. A way of starting that answered nothing also left no trace of why.
- Behavior to keep:
  - A name from outside (`example.com`) is refused in every way of starting, wherever it resolves without the option.
  - The Mac's own `.local` name is asked too, and skipped only where `/etc/hosts` names it.
  - A way that answers nothing prints the end of its error, with no address and no host name.
- Touches:
  - Upstream files changed:
    - `docs/internals/network.md`: "What `--no-network` holds"
  - New files of the fork:
    - `scripts/check-no-network.sh`
- Proof: `scripts/check-no-network.sh` on a Mac with a network; the "No network" step of the Mac job on `macos-15`.
- On upstream sync: nothing of upstream's runs differently. Keep the outside name: it is what still shows a leak where
  the own name is in `/etc/hosts`.
- Depends on: `no-network-loopback-only.md`
