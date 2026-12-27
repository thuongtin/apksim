# The app shells of a signed build hold a copy of apksim-app signed by nobody

- PR: #PRNUM, on thuongtin/apksim
- Why: with `apksim-app` signed by a Developer ID, macOS 27 called every shell's bundle damaged and each window instance
  stayed at "opening".
- Behavior to keep:
  - a shell's program never carries a Team ID; it keeps the hardened runtime and `apksim-app`'s entitlements;
  - a new `apksim-app`, or a shell an earlier build filled with the signed one, is made anew; `codesign` runs once per
    build of `apksim-app`, not once per launch;
  - with no `codesign`, or a quarantined `apksim-app`, the app runs as `java` with one line, with no half-written file;
  - a local build's shells hold `apksim-app` byte for byte.
- Touches:
  - Upstream files changed:
    - `native/apksim-client.c`: `signed_stub` and its use in `take_shell`
    - `scripts/run-quick-checks.py`, `.github/workflows/ci.yml`, `.github/workflows/release.yml`: run the check
    - `docs/internals/mac-window.md`, `docs/internals/scripts-docs-ci.md`
  - New files of the fork:
    - `scripts/app-shell-check.py`
- Proof: `python3 scripts/app-shell-check.py` (a Mac; no signing key)
- On upstream sync: keep it as long as the shells are; `apksim-app` must not be cloned into a bundle with its release
  signature.
- Depends on: mac-app-identity
