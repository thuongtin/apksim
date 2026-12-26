# This record, and the check that keeps it whole

- PR: #15
- Why: git shows which lines the fork changed, not why, so a sync from upstream could drop a change without anybody
  noticing.
- Behavior to keep:
  - A session that starts in this repository is told that it is a fork, and to read `fork/README.md` before a sync.
  - The quick checks fail, naming the entry, when an entry lacks a field or names a file or a script that is gone. No
    entries, or no folder, passes.
- Touches:
  - Upstream files changed:
    - `AGENTS.md`: "This is a fork"
    - `scripts/run-quick-checks.py`: the check's two lines
    - `docs/internals/scripts-docs-ci.md`: the check's description
  - New files of the fork:
    - `fork/README.md`
    - `scripts/check-fork-changes.py`
- Proof: `python3 scripts/check-fork-changes.py --self-test` and `python3 scripts/check-fork-changes.py`
- On upstream sync: keep the section in `AGENTS.md` and the two lines in the quick checks beside whatever upstream adds
  there. It stays as long as this is a fork.
- Depends on: none

The earlier syncs #31, #85, #97, #101, #114, #118, #120, #122, #124 and #125 updated this record or the
entries they affected rather than adding a behavior. The retired behaviors from #39, #42, #44 and #45 are accounted for
under "Dropped changes" in the fork README. The documentation from #27 on native code checks is retained in
the limitations page and the loader notes alongside upstream's explanation (1498).
