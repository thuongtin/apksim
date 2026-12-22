# Resource package ids are unsigned

- PR: #48, on thuongtin/apksim
- Why: aapt2 gives a feature split any package id from 0x7f to 0xff. Robolectric's `DynamicRefTable` indexed its table
  with the id as a signed Java byte, so an app with a split built at 0x80 or above ended before its first frame
  (`ArrayIndexOutOfBoundsException: Index -128 out of bounds for length 256` in `AssetManager.nativeSetApkAssets`).
- Behavior to keep:
  - Every package id from 0x02 to 0xff can be mapped and looked up (what the check covers).
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/MappedResourcesCheck.java`: `packageIds`, the check
    - `scripts/check-mapped-resources.sh`: its comment names the check
    - `docs/internals/robolectric-overrides.md`: the entry about the copy
  - New files of the fork:
    - `runtime/src/main/java/org/robolectric/res/android/DynamicRefTable.java`: apksim's copy of Robolectric's class
- Proof: `scripts/check-mapped-resources.sh`, after `scripts/build.sh`: it prints `package ids: 254 mapped and looked up`.
- On upstream sync: drop this change when upstream passes the proof without the copy. At a Robolectric upgrade, copy its
  class again and make the two unsigned reads again, or drop the copy when Robolectric reads the id unsigned.
