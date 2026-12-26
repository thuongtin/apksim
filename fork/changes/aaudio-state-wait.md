# AAudio waits for a state change without polling

- PR: #115, on thuongtin/apksim
- Why: a thread waiting for the stream to change state woke every millisecond, even on a silent, idle stream.
- Behavior to keep:
  - Wait only while the state matches. Wake all waiters on a transition, including a callback returning STOP.
    A spurious wake must not renew the timeout. No polling or mutex on the render path.
  - Finish waiting before closing the stream. Output stays opt-in and muted.
- Touches:
  - Upstream files changed:
    - `native/aaudio.c`: Stream, publishState, render, closeStream, requestStart, halt and waitForStateChange
    - `scripts/aaudio-output-check.c`: idle wake count and callback stop with two waiters
    - `docs/internals/native.md`, `docs/internals/scripts-docs-ci.md`, `website/docs/configuration-reference.md`: audio notes
- Proof: on a Mac with a default output device, `scripts/aaudio-output-check.sh` and `scripts/aaudio-launch-check.sh`.
- On upstream sync: keep the state notifications with every state writer. Drop this change when upstream passes
  the wait checks without polling.
- Depends on: none.
