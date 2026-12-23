# The loader changes code, not the data beside it

- PR: #72, on thuongtin/apksim
- Why: the loader replaces `mrs xN, tpidr_el0` in a library's code. It did so in the whole executable segment, where read-only
  data can lie too. Superpack, which unpacks Meta's libraries, has that word in a table there and wrote the replaced one into
  every library it unpacked, so a large messenger ended in a SIGBUS in the first one's `JNI_OnLoad`.
- Behavior to keep:
  - A word in a section of data keeps its bytes, wherever that section is.
  - A word that a section of code and one of data both cover is code: section headers may be wrong.
  - Code that is in no section, or in a library without section headers, is still changed.
- Touches:
  - Upstream files changed:
    - `native/elfloader.c`: `in_data_section`, `patch_thread_pointer`
    - `.github/workflows/ci.yml`: `loader_re` knows the fixture's files
    - `testapks/loader-fixture/build.sh`: builds the fixtures
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/NativeLoaderTest.kt`: `dataBetweenCodeIsLeftAlone`,
      `codeUnderADataHeaderIsChanged`
    - `docs/internals/native.md`: the paragraph on the thread pointer
  - New files of the fork:
    - `testapks/loader-fixture/codedatafixture.c`
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/CodeDataFixture.kt`
    - `testapks/composeapp/app/src/main/jniLibs/arm64-v8a/libcodedatafixture.so`: a fixture, built
    - `testapks/composeapp/app/src/main/jniLibs/arm64-v8a/libcodedataoverlapfixture.so`: a fixture, built
    - `testapks/composeapp/app/src/main/jniLibs/x86_64/libcodedatafixture.so`: a fixture, built
    - `testapks/composeapp/app/src/main/jniLibs/x86_64/libcodedataoverlapfixture.so`: a fixture, built
- Proof: `NativeLoaderTest.dataBetweenCodeIsLeftAlone` and `codeUnderADataHeaderIsChanged`, on an arm64 machine (`scripts/native-loader-check.sh`, on a Mac)
- On upstream sync: when upstream changes only code itself, take its code if the test passes with it.
- Depends on: none.
