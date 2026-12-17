# AGENTS.md — Working on this repository

Guidance for automated agents (and humans) making changes here. Most of this repo
is ordinary Android/library work. Two areas need care.

---

## ⚠️ Never run the upstream sync unattended

`scripts/sync_llamacpp.sh` **stages** upstream `llama.cpp` sources into a dated
directory under `build/llamacpp-sync/<timestamp>/`. **It does not modify
`llamaCpp/src/main/cpp/lib`.**

That is deliberate. Replacing the synced tree is a **thinking task, not an
automatic one**, and must not be done as a side effect of some other request.

### Why it is dangerous to automate

- The synced tree (`llamaCpp/src/main/cpp/lib`) is vendored code, but it is **also**
  the carrier for local patches in `llamaCpp/patches/`. A wipe-and-copy drops them.
- Upstream API changes routinely break `llamaCpp/src/main/cpp/jni.cpp`, which is
  hand-written and ours. Expect to fix it as part of a sync.
- The build is slow (~8 min per ABI with parallelism capped) and a broken sync is
  not obviously broken until you try to compile.

### The correct procedure (human-in-the-loop)

1. Stage it: `./scripts/sync_llamacpp.sh`
2. **Review the diff.** Use `diff -ru <lib> <staged>` (or `diff -rq` for names only).
3. Check each patch still applies:
   ```bash
   ls llamaCpp/patches/*.patch
   for p in llamaCpp/patches/*.patch; do
     git apply --check "$p" || echo "NEEDS REGEN: $p"
   done
   ```
4. If and only if the diff is acceptable, replace the tree deliberately:
   ```bash
   rm -rf llamaCpp/src/main/cpp/lib/* && cp -r build/llamacpp-sync/<stamp>/. llamaCpp/src/main/cpp/lib/
   git apply llamaCpp/patches/*.patch
   ```
5. Build every ABI: `./gradlew :llamaCpp:assembleDebug`
6. Commit the sync + patch changes together as one reviewable commit.

If an agent was asked to "update llama.cpp", it should do steps 1–2 and **stop**,
presenting the diff for review — not proceed to step 4.

---

## Build environment

- **Gradle JVM.** Gradle 8.14.3 runs on JDK 8..24 only. `gradle/gradle-daemon-jvm.properties`
  pins JDK 17. If import fails with "incompatible with the Gradle JVM version", do not
  change the Gradle version — check that pin first.
- **NDK.** Verify the pinned NDK actually has `toolchains/llvm/prebuilt` before
  blaming the project; a partial NDK install surfaces as "CMAKE_C_COMPILER is not a
  full path".
- **Parallelism is capped on purpose.** `org.gradle.workers.max=2` in
  `gradle.properties` and `LLAMA_JOBS=2` in `CMakeLists.txt`. The arm64-v8a build
  compiles ~390 objects into 6 LTO targets; unbounded parallelism has crashed dev
  machines. Do not raise these caps in a commit.
- **ABIs.** Default is all four: `arm64-v8a, armeabi-v7a, x86_64, x86`. Override per
  machine with `-PnativeArchitectures=arm64-v8a,x86_64` to cut build time. 32-bit
  ABIs use the portable generic target (slower; `ggml-cpu/arch` only ships 64-bit
  optimized sources).
- **Compilers.** Kotlin `2.3.20`; `composePlugin` in `libs.versions.toml` is the
  Kotlin Compose compiler plugin and **must match the Kotlin version**. Never bump
  it alone.

## Dependencies held back on purpose

`androidx.core:core-ktx` (1.18.0) and `androidx.lifecycle` (2.10.0) are at the
newest versions compatible with AGP 8.13.0 / `compileSdk 36`. Newer versions
require AGP 9.1.0 and `compileSdk 37`. The IDE will flag them as outdated — that is
expected. Do not "fix" it by bumping them; see `OPTIMIZATIONS.md`.

## Before changing the synced native tree

Read `JOURNAL.md` first. It records the lineage (`llama.cpp` → `cui-llama.rn` →
this repo), the patch workflow, and the architectural rules that must keep holding
(FD-based loading, binding-layer isolation, `LM_`/`lm_` symbol prefixing).

## Publishing

The artifact is published via `mavenPublish` + `nmcp`. Bumping the published version
means editing `VERSION_NAME` in `gradle.properties`. Validate publishing config with
`./gradlew :llamaCpp:generatePomFileForMavenPublication`.

> [!CAUTION]
> **Never pass `-PnativeArchitectures` to a publish task.**
> That property filters `abiFilters` as well as the native build, so a publish run
> with it ships an AAR missing ABIs. This is exactly how **0.5.0** was released
> with only `arm64-v8a` (published with `-PnativeArchitectures=arm64-v8a`), which
> silently broke every emulator and 32-bit device. `llamaCpp/build.gradle.kts` now
> throws a `GradleException` if a publishing task sees that property set — do not
> "fix" that guard by removing it.

Publish with the full ABI set:

```bash
./gradlew :llamaCpp:publishToMavenCentral
```

The native build for all four ABIs is slow (arm64-v8a alone is ~8 min with
`--max-workers=2`, plus three more ABIs). Just wait for it — do not speed it up
with `-PnativeArchitectures`.

After uploading, confirm the artifact really contains all ABIs before releasing in
the Portal:

```bash
unzip -l llamaCpp/build/outputs/aar/llamaCpp-release.aar | grep 'jni/'
```
