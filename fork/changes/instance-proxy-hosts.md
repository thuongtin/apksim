# Validate proxy hosts before an instance is created or started

- PR: #133
- Why: the URL pattern alone admitted invalid bracketed hosts and abbreviated IPv4. The browser then failed every page.
- Behavior to keep:
  - The CLI and manager refuse an invalid browser proxy before launch, without repeating the address or using a direct connection.
  - A new saved proxy gets the same host checks. An old one with a malformed host is listed, but still cannot start.
  - IPv6 in URLs must have brackets; a separate host field can also take bare IPv6. A blank environment variable means no proxy.
- Touches:
  - Upstream files changed: none
  - New files of the fork:
    - `scripts/instance.py`, `scripts/instance-check.py`
    - `manager/Sources/ManagerCore/CoreWords.swift`, `manager/Tests/ManagerCoreTests/CoreWordsTests.swift`
    - `docs/instances.md`, `docs/internals/browser.md`
- Proof: `python3 -B scripts/instance-check.py` and `(cd manager && swift test)`.
- On upstream sync: keep new address checks separate from reading old manifests, and keep both refusal messages translated.
- Depends on: `instance-browser-proxy.md`, `browser-proxy-follow-ups.md`
