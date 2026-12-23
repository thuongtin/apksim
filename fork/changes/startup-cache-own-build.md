# The startup cache of a build that is not published

- PR: #NN, on thuongtin/apksim
- Why: an installed release downloads the test app its startup cache is trained on from the release of its version. A
  build of one's own, such as the engine inside the manager, has no such release: the download got 404, the first launch
  had promised faster ones, and the later ones said nothing. Without the cache an instance takes about 116 MB instead of 72.
- Behavior to keep:
  - A package folder (`APKSIM_PACKAGE_DIR_ONLY=1`) has the test app in `work/testapp.apk`, and its first launch builds the
    cache with no download. The tarball of a release has no test app, as before.
  - An installed release trains without being given an APK only on a file with the hash in `work/testapp.sha256`.
  - After a failed training, each launch says that the cache is missing and why, until one succeeds.
  - A training that succeeds removes the test apps of other releases from the state folder.
- Not done: the manager does not show a failed training. A cache is never trained on the app being launched, because
  training runs it outside the sandbox.
- Touches:
  - Upstream files changed:
    - `apksim`: `start_training`
    - `scripts/train.sh`
    - `scripts/package-release.sh`
    - `scripts/check-train-status.sh`
    - `docs/internals/releases-and-linux.md`, `docs/internals/scripts-docs-ci.md`
- Proof:

  ```bash
  scripts/check-train-status.sh
  ```

  By hand: package with `APKSIM_PACKAGE_DIR_ONLY=1`, launch from it with an empty `APKSIM_HOME` and no network, and
  `app.aot` is there about a minute later.
- On upstream sync: keep.
- Depends on: none.
