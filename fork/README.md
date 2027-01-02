# What this fork changes

This repository (thuongtin/apksim) is a fork of [aglose/apksim](https://github.com/aglose/apksim). `fork/changes/` has
one file for each change of behavior the fork carries, so that whoever brings in upstream's work next knows what must
still be true afterwards, and how to prove it. Git shows which lines differ; it does not say why, or what a conflict
must not lose.

- Last upstream commit synced: `b5c5db61903c62bdbcccf56db06552613a53d9ef` (2026-12-31, 69 commits after 11a10eb05)

That is `git merge-base origin/main upstream/main`, with `upstream` a remote for aglose/apksim.

## An entry

A pull request that changes behavior adds `fork/changes/<slug>.md` in the same pull request: one file per change, so
that pull requests do not conflict here. In English, short, with no email address, path of somebody's machine or
secret. A later pull request that alters a recorded change updates its entry.

```markdown
# The change, in one line

- PR: #N, on thuongtin/apksim
- Why: the reason the fork needs it
- Behavior to keep:
  - what must be true after a sync, as something that can be checked
- Touches:
  - Upstream files changed:
    - `path/from/the/root`: the functions or sections changed (where conflicts will be)
  - New files of the fork:
    - `path/from/the/root`
- Proof: the commands that show the behavior is there, in backticks or a code block
- On upstream sync: how to settle a conflict, and when the change may be dropped
- Depends on: other entries it needs, or none
```

`Depends on` may be left out; every other field is required. An item under `Touches` starts with its file, or a list of
them, in backticks, as paths from the root (after one, `Name.java` may stand for a file in the same folder); what it
says about them follows a colon, not bullets of its own. `Proof` names its scripts by their paths from the root too.

`python3 scripts/check-fork-changes.py` (a quick check) fails, naming the entry, when a field is missing or when a file
under `Touches` or a script in `Proof` no longer exists. It does not run the proofs. CI skips the quick checks when a
pull request changes only documentation (Markdown, `docs/`, `website/`, `.claude/`): run it by hand when such a one
changes an entry, or moves a file.

## Bringing in upstream's work

1. Read every file in `fork/changes/` before merging anything.
2. In a worktree of its own (other sessions may be working in this folder), start a branch from `origin/main` and merge
   upstream into it. Do not rebase `main`.

   ```bash
   git fetch origin && git fetch upstream
   git worktree add --no-track -b sync-upstream DIR origin/main && cd DIR
   git merge upstream/main
   ```

   When `main` moves on meanwhile, `git merge origin/main` into this branch. Do not rebase it, although `AGENTS.md` asks
   that of other branches: a rebase drops the merge and makes new commits of upstream's.

3. Settle each conflict by hand, with the entries whose `Touches` names the file. Do not take upstream's version of a
   whole file (`git checkout --theirs`, `-X theirs`): that drops the fork's change without a word. A file that merged
   without a conflict can still have lost the behavior, for example when upstream moved the code to another place.
4. Go through `Behavior to keep` of every entry against the merged code, not only those that conflicted.
5. Rebuild what the merge changed (`scripts/build.sh`, `scripts/build-native.sh`, `scripts/train.sh`), then run the
   `Proof` of every entry and `python3 scripts/run-quick-checks.py -j 4`.
6. A change may be dropped only when upstream has its equivalent and the proof still passes with upstream's code. Delete
   its entry in the same pull request and say why under "Dropped changes" below. An entry whose files or proof moved is
   updated.
7. Write the new upstream commit at the top of this file, push the branch (`git push -u origin sync-upstream`), and
   open a pull request into this fork's `main` (`gh pr create --repo thuongtin/apksim --base main`), never into
   upstream. Say in it which proofs were run.
8. That pull request is merged with a merge commit, not squashed or rebased: otherwise git does not record that upstream
   was merged, and the next sync meets the same conflicts again. The fork's owner does it, with the GitHub noreply
   address as the commit's email: `.claude/hooks/guard-command.py` lets agents only squash or rebase.

## Dropped changes

One line each: the change, its pull request, the sync that dropped it, and why.

- `JNI_OnLoad` is looked up in the libraries a library needs too (#39): dropped in the sync to 12dff698, upstream merged the
  same lookup as its 1135. The fork's test, which counts the calls, stays.
- scanf with more than 12 conversions (part of #40), and `pthread_cleanup_push`, `pthread_exit` and `pthread_gettid_np` (part
  of #49): dropped in the sync to 12dff698, upstream has them (its 1210 and `ca589eb2`). The rest of both entries stays.
- A key leaves touch mode (`TouchMode.left`, part of #92): dropped in the sync to 12dff698, upstream's
  `ShadowSimViewRootImpl.ensureTouchMode` does it. The rest of the entry stays.
- `registerFrameCommitCallback` is answered (#45): dropped in the sync to d3789fdf, upstream merged the same code as its 1152.
- The keyboard's insets belong to the window that has the input (#44): dropped in the sync to d3789fdf, upstream merged the
  same code as its 1151.
- React Native timers under another package stay on the frame clock (#42): dropped in the sync to d3789fdf, upstream merged
  the same code as its 1150.
- The errno of a failed `pread` and `pwrite` (part of #49), and of `preadv`, `pwritev` and their 64 names (part of #78):
  dropped in the sync to e03403db, upstream has it (`native/bionic.c`). The rest of both entries stays: `getcwd`'s errno,
  and `epoll_pwait64` and the Linux `nativeLoad` argument.
- The exit line's own sentence about the APK's ABIs (part of #95): dropped in the sync to e325e7cb, upstream's `ElfLoader`
  refuses a library built for another CPU, and the exit line of a crash over it says which it has (its 1429). The fork's
  sentence also blamed the ABI for crashes over other libraries. The rest of the entry stays.
- `@CriticalNative` methods called with their arguments alone (#52): dropped in the sync to f619dbb4f, upstream does it
  (6cffcd402, `native/criticalnative.h`). The fork's entry, stubs and fixture are gone; `NativeLoaderTest` keeps checking
  a method of 55 arguments on both platforms.
- `setprop` refuses every `ro.*` (part of #157): dropped in the sync to 1aeb571f4, upstream's `SysProps` makes a `ro.*`
  write-once, in native code too. The fork still refuses the simulated phone's `gsm.` and `persist.radio.` keys.
- The ART engine removes its Binder sockets and folder in `art/Main.java` (part of #164): dropped in the sync to
  1aeb571f4, upstream's `ArtBinders` does it, also after a `kill -9`. `scripts/art-processes-check.py` passes.
- The known limit that a beamed instance has no `JavaScriptSandbox`, and `jsengine-check.py` expecting the refusal (part of
  #166): dropped in the sync to f1838f079, upstream's #1674 lets a beamed instance start the engine.
- JNI strings outside the BMP are UTF-8 (#138): dropped in the sync to 11a10eb05, upstream has it (its 1712 and 1728,
  `native/jnistrings.h`). `NativeLoaderTest.jniStringsAreUtf8OutsideTheBmp` and `stringfixture.c` stay.
