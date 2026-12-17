# Optimizations & Future Work

Candidate improvements noticed while modernizing the build. None of these are
blocking; they are recorded here so they are not rediscovered.

## Dependencies held back on purpose

These are at their newest versions *compatible with AGP 8.13.0 / `compileSdk 36`*.
Bumping them requires upgrading AGP to 9.1.0 and `compileSdk` to 37 first:

| Dependency | Current | Newest | Blocker |
| --- | --- | --- | --- |
| `androidx.core:core-ktx` | 1.18.0 | 1.20.0 | 1.19+ requires AGP 9.1.0 and `compileSdk 37` |
| `androidx.lifecycle:lifecycle-runtime-ktx` | 2.10.0 | 2.11.1 | 2.11+ requires AGP 9.1.0 and `compileSdk 37` |
| `androidx.lifecycle:lifecycle-viewmodel-compose` | 2.10.0 | 2.11.1 | same |
| `androidx.compose:compose-bom` | 2025.09.00 | 2026.12.00 | major bump; re-verify Compose APIs after moving |
| `kotlin-compose` plugin (`composePlugin`) | 2.3.20 | 2.5.0 | **must match the Kotlin version** (`kotlin = 2.3.20`). Bumping it alone breaks the build; it moves only with a Kotlin upgrade. |

The IDE will flag these as "a newer version is available". That is expected.

Updated in this pass (safe, no API fallout): `appcompat` 1.8.0,
`material` 1.14.0, `mavenPublish` 0.37.0, `nmcp` 1.6.2.

## AGP 9 migration (the unlock for the table above)

Moving to AGP 9.x would unblock all of the held-back dependencies at once, but it is
a real migration, not a version bump:

- New plugin DSL / built-in Kotlin (`org.jetbrains.kotlin.android` is removed in
  AGP 9; Kotlin support is built in).
- `compileSdk` 37.
- Possibly Gradle 9.x (AGP 9 pairs with it), which also removes the JDK-17 pin
  constraint if desired.
- Re-verify `externalNativeBuild`/`cmake` DSL, the maven-publish plugin
  compatibility, and the `nmcp` configuration.

Plan this as its own task with a full build verification per ABI.

## Compose BOM upgrade

`compose-bom` 2025.09.00 -> 2026.12.00 is a major jump. The BOM pins compatible
`ui`/`material3` versions, so the risk is API deprecations in Compose, not in this
library. Verify the sample app (`app/`) compiles and looks correct after the bump.

## Build time

An `arm64-v8a` build of `llamaCpp` takes roughly 8 minutes with parallelism capped
at 2 (6 LTO targets x ~390 objects). Options if that becomes painful:

- Build a single ABI locally by default via
  `-PnativeArchitectures=arm64-v8a,x86_64`, and keep all four only in CI/release.
- Investigate whether all 6 `arm64-v8a` targets are actually needed (the library
  selects one at runtime); dropping unused targets would cut build time
  substantially but changes the runtime dispatch, so treat as a design change.
- `-flto` is applied per-target in `CMakeLists.txt`; LTO is a large share of the
  link time. Consider whether it is worth it for the non-release variants.

## CMake sandboxing / CMake version

`externalNativeBuild.cmake.version = "3.22.1"` is the SDK's bundled CMake. That is
old relative to the NDK 30 toolchain; it works, but if a future NDK requires a newer
CMake, bump it here (and ensure the SDK has that CMake installed).

## Dead / removable code

- `llamaCpp/build.gradle.kts` had a commented-out `prefab` block plus the
  `detectTargetPlatform()` / `libsForPlatform` helpers that only fed it — removed in
  this pass. `app/build.gradle.kts` had `buildFeatures { prefab = true }` still
  enabled; that is harmless but can be dropped if prefab publishing is not planned.
- `app/src/main/java/org/nehuatl/sample` — sample app; keep it compiling as the
  integration test for the library API.

## Warnings worth cleaning up

- `LLamaContext.kt` has 4 unchecked-cast warnings (`Any?` -> `List<Int>` etc. at
  lines ~125, 182, 209, 212) from JNI return values. Replacing the casts with
  explicit null/type validation would both silence the warnings and prevent
  `ClassCastException` from a malformed native return.
- `llamaCpp/build.gradle.kts` minor style: `nativeArchitectures` property uses a
  call chain that could be a `Sequence`; a trailing comma is missing in the cmake
  `arguments` list.
- `.idea/` files are checked into git (`gradle.xml`, `misc.xml`, `compiler.xml`).
  The IDE rewrites them whenever the project JDK changes, producing noisy diffs.
  Consider untracking them (`.gitignore`) if the team is comfortable with each
  developer regenerating their own.
