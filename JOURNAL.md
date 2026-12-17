# Journal

Operational knowledge accumulated while working on this library. Unlike a roadmap
(pending work), this records *how things got the way they are* and the rules that
must keep holding. See [OPTIMIZATIONS.md](OPTIMIZATIONS.md) for future work.

---

## Native codebase lineage

The native engine is not vendored from `llama.cpp` directly. It arrives through an
intermediate fork:

```
llama.cpp (upstream)  ->  cui-llama.rn (modernized wrapper)  ->  llamaCpp/src/main/cpp/lib
```

- `llamaCpp/src/main/cpp/lib` is **synced**, not hand-edited.
- `llamaCpp/src/main/cpp/jni.cpp` and the Kotlin layer are **ours**, hand-written.
- `llamaCpp/src/main/cpp/CMakeLists.txt` is ours and globs the synced sources.

## The sync is a staged, manual process — use patches

`scripts/sync_llamacpp.sh` is **non-destructive**. It copies the upstream sources
into a dated staging directory under `build/llamacpp-sync/<timestamp>/` and leaves
`llamaCpp/src/main/cpp/lib` untouched.

Replacing the synced tree is a separate, deliberate, reviewed step:

1. stage upstream sources (`./scripts/sync_llamacpp.sh`)
2. diff the staged tree against `cpp/lib` and review
3. check each patch in `llamaCpp/patches/*.patch` still applies
4. only then `rm -rf cpp/lib/*` and copy the staged tree in
5. re-apply the patches, build every ABI, commit together

The full checklist lives in [AGENTS.md](AGENTS.md).

**Why it is guarded this way (not automated):**

- The synced tree carries our local patches. A wipe-and-copy drops them unless they
  live in `llamaCpp/patches/`.
- Upstream API changes routinely break the hand-written `jni.cpp`; a sync usually
  needs manual fixes.
- An unattended sync that lands broken is only discovered after a ~8 minute build.
- Any hand-edit to a file under `cpp/lib/` is still lost on the next *real* sync
  unless it is captured as a patch in `llamaCpp/patches/`.

To add a local change to the synced code:

```bash
# edit llamaCpp/src/main/cpp/lib/<file>, then
git diff llamaCpp/src/main/cpp/lib > llamaCpp/patches/<name>.patch
```

The script expects a `temp_cui_llama_rn` directory next to the repo; it exits if
missing. It is not created automatically.

## Current local patches

| Patch | Purpose |
| --- | --- |
| `llamaCpp/patches/tiyat-pretokenizer.patch` | Adds the `tiyat` pre-tokenizer mode (`LLAMA_VOCAB_PRE_TYPE_TIYAT = 999`), used by an in-house company model. Byte-level BPE with no pre-splitting (`regex_exprs = {}`, `clean_spaces = false`). |

## Architectural rules that must keep holding

- **File descriptors, not paths.** Android scoped storage means native code cannot
  open model files by path. The library passes raw FDs. Do not reintroduce
  path-based loading; it breaks on modern Android.
- **Keep the binding layer thin and separate.** `jni.cpp` + Kotlin live outside
  `cpp/lib` so the synced code can be replaced wholesale. Adding business logic to
  the synced tree makes future syncs painful.
- **`LM_`/`lm_` symbol prefixing.** The synced sources are built with `LM_`-prefixed
  `ggml`/`llama` symbols (see the `-DLM_GGML_*` flags in `CMakeLists.txt`) so an app
  that also bundles e.g. `whisper.cpp` does not hit duplicate symbol errors.
- **ABIs.** `arm64-v8a` and `x86_64` get accelerated targets; `armeabi-v7a` and
  `x86` fall back to the portable generic `rnllama` target because `ggml-cpu/arch`
  only ships optimized sources for the 64-bit archs.

## Build environment constraints

- Gradle 8.14.3 runs on JDK 8..24 only. `gradle/gradle-daemon-jvm.properties` pins
  the daemon to JDK 17 so a newer JDK (the JDK 25 bundled with recent Android
  Studio) does not break project import.
- The pinned NDK matters: a partial NDK install has no `toolchains/llvm/prebuilt`,
  which surfaces as "CMAKE_C_COMPILER is not a full path". Verify a new NDK has that
  directory before blaming the project.
- The native build compiles `llama.cpp` into 6 LTO-enabled targets for `arm64-v8a`
  (~390 objects each). Build parallelism is capped
  (`org.gradle.workers.max=2`, `LLAMA_JOBS=2`) — unbounded parallelism can exhaust
  RAM and crash a dev machine.
- Some AndroidX minor bumps are actually breaking: `androidx.core` 1.19+ and
  `androidx.lifecycle` 2.11+ require AGP 9.1 and `compileSdk 37`. Those versions
  stay pinned until the AGP upgrade. See `OPTIMIZATIONS.md`.
