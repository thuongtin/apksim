# An APK's native libraries stay in the app's library folder

- PR: #91, on thuongtin/apksim
- Why: an entry's name was used as a path. `lib/arm64-v8a/../../x.so` wrote over a file of apksim's state folder (with
  `--no-sandbox`, any file of the user's that ends in `.so`), and `lib/arm64-v8a/sub/x.so` ended the extraction: the app had
  none of the libraries after it. Android's installer takes only the entries directly in `lib/ABI/`.
- Behavior to keep:
  - An entry with a folder in its name after `lib/ABI/` is not extracted, and the others are.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/ElfLoader.java`: `extract`
    - `scripts/run-quick-checks.py`: the check
    - `docs/internals/native.md`, `docs/internals/scripts-docs-ci.md`
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/NativeLibsCheck.java`
    - `scripts/check-native-libs.sh`
- Proof: `scripts/check-native-libs.sh`
- On upstream sync: drop this change when upstream passes the proof without it.
- Depends on: none.
