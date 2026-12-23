# A class with a loop of nearly 32 KB

- PR: #82, on thuongtin/apksim
- Why: ASM 9.11 cannot write a method where widening one jump pushes a jump back over 32 KB. The class did not translate
  (`ArrayIndexOutOfBoundsException` in `ClassReader.readLabel`). A large business chat app has its activity for links in
  such a class, and two large social apps have one such class each.
- Behavior to keep:
  - When ASM fails that way, the class is translated again with its methods over 32 KB split.
  - A class that ASM can write is translated once, and to the same bytes as before.
- Not done: ASM's fault itself, which its latest release (9.11.1) has too. `FrameworkFlattener` and
  `scripts/relocate-libs.java`, which write the framework's and the libraries' classes with ASM, have no such retry and would
  stop the build.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/dex/ClassTranslator.java`: `divide`, `owner`, `divideLongMethods`, `measured`
    - `testapks/translator-fixture/build.sh`
    - `docs/internals/translator-and-caches.md`
  - New files of the fork: `testapks/translator-fixture/wide-jumps.dex`
- Proof:

  ```bash
  scripts/check-translator.sh
  ```
- On upstream sync: drop this change when upstream passes the proof without it, or when ASM's reader takes such a jump.
- Depends on: none.
