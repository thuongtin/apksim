# Preserve spaces in single control file arguments

- PR: #134, on thuongtin/apksim
- Why: Saving a recording could write just the last word of the requested path.
- Behavior to keep: use the exact path from the control line, also after checked and optional arguments.
  Keep the duration before or after the recording path. List commands keep their existing grammar.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/Control.java`, `ControlCheck.java`: argument boundaries and checks
    - `docs/flight-recorder.md`, `docs/internals/control-commands.md`
  - New files of the fork: none
- Proof: `scripts/check-control-auth.sh`
- On upstream sync: keep the command-specific boundaries until upstream handles the same paths and passes the checks.
