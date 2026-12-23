# The startup cache of a build that is not published

- PR: #88, on thuongtin/apksim
- Why: an installed release downloads the test app its startup cache is trained on from the release of its version. A
  build of one's own, such as the engine inside the manager, has no such release: the download got 404, the first launch
  had promised faster ones, and the later ones said nothing. Without the cache an instance takes about 116 MB instead of 72.
- Behavior to keep:
  - A package folder (`APKSIM_PACKAGE_DIR_ONLY=1`) has the test app in `work/testapp.apk`, and its first launch builds the
    cache with no download. The tarball of a release has no test app, as before.
  - An installed release trains without being given an APK only on a file with the hash in `work/testapp.sha256`; on
    nothing when that file is missing or empty.
  - However a training ends without a cache (a failed download or stage, a full disk, killed, by hand or in the
    background), `train.failed` has a reason, and each launch says it until a training succeeds, except while one runs.
    Only when the disk has no room for that line is there none, or the one from before.
  - A reason of another install, another release or an older build is ignored, and so is the empty file of older
    releases: neither shown nor a reason to wait. One a training on an APK passed by hand left is shown but holds
    nothing back.
  - The reason never names a log that the next training writes over.
  - A training that succeeds removes a test app from the state folder only when training downloaded it, it is unchanged,
    and no install that used it is still at that release. Everything else there stays.
- Not done: the manager does not show a failed training. A cache is never trained on the app being launched, because
  training runs it outside the sandbox. The test apps that releases before this one downloaded stay, because nothing
  tells them from a file of the user's. A process that got the number in a killed training's `train.pid` keeps launches
  from training until it ends, as before.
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
  `app.aot` is there about a minute later. Kill the training (`train.pid`) and launch again: the launch says that the
  last training did not finish, and `apksim --train` builds the cache.
- On upstream sync: keep.
- Depends on: none.
