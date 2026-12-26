# Accents kept on Return, the batch form in a small window, no rationale for a granted permission

- PR: #121, on thuongtin/apksim
- Why: typing "Ma" and Return chose the existing "Mã"; the batch form was 1320x780 even in a smaller window, which cut off
  its edges and buttons; a permission denied once and then granted by a launch option still asked for a rationale.
- Behavior to keep:
  - In a field that may make a new value, Return right after typing never takes a name that differs from the text in its
    accents. Typing without accents still finds it, part of a name still takes the suggestion, case alone does not count.
  - The batch form is 1320x780 where there is room and fits the window's smallest size (1100x640), with every button in
    sight.
  - In the batch form at that size, a field's suggestions are whole or scroll, the highlighted row is in sight and the
    "Tạo" row can be clicked; opening them moves nothing else.
  - No category is made named "Chưa xếp", with or without accents; the "Đã chọn" row names what is chosen.
  - `shouldShowRequestPermissionRationale` is false while the app has the permission; nothing is stored for it.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/health/ShadowSimPackageManager.java`: `shouldShowRequestPermissionRationale`
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/PermissionsActivity.kt`: "Show rationale"
  - New files of the fork:
    - `manager/Tests/ApksimManagerTests/SheetSizeTests.swift`
- Proof: `swift test --package-path manager`, and `python3 scripts/permission-persist-check.py STATE_DIR
  testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk`
- On upstream sync: the manager is the fork's. Keep the override unless upstream answers false for a granted permission.
- Depends on: `manager-return-key.md`, `runtime-permissions-kept.md`
