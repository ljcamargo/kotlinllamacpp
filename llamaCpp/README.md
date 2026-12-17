# llamaCpp Native Library

This module contains the Android bindings and the core C++ inference engine based on `llama.cpp`.

## Native Codebase Synchronization

To keep the native inference engine up-to-date with the latest developments in the ecosystem, this project can pull code from a modernized fork maintained by the community (`cui-llama.rn`).

> [!WARNING]
> **Syncing is a manual, reviewed process — not a one-command update.**
> The sync tool **stages** upstream sources into a dated directory; it does not
> overwrite `src/main/cpp/lib`. Replacing the synced tree is a deliberate step
> that must be diffed and reviewed first, because the tree also carries our local
> patches (`llamaCpp/patches/`) and our hand-written `jni.cpp` depends on its APIs.
> Do not automate this. See [AGENTS.md](../AGENTS.md) for the full procedure and
> [JOURNAL.md](../JOURNAL.md) for why.

### Prerequisites
- `git`
- `bash` (or Git Bash on Windows)
- a local clone of the upstream fork at `temp_cui_llama_rn/` next to the repo

### How to Sync
Run the script from the root of the project to **stage** the upstream sources:

```bash
./scripts/sync_llamacpp.sh
```

It prints the staging path and the review checklist. **Nothing is overwritten.**
Then follow the human-in-the-loop procedure in [AGENTS.md](../AGENTS.md): diff,
verify the patches, and only then replace the tree deliberately.

### What the Sync Covers
1.  **Upstream Sources**: Fetches the modernized wrappers and core files.
2.  **Symbol Prefixing**: The build applies `LM_`/`lm_` prefixes to `ggml` and `llama` symbols (see `-DLM_GGML_*` flags in `CMakeLists.txt`). This avoids naming collisions if your app bundles another native library using a different `ggml` (like `whisper.cpp`).
3.  **Modern Layout**: Organizes files into the modular directory structure (`common`, `models`, `tools`, etc.).
4.  **Patches**: Local patches are re-applied after a sync — specialized Android fixes and the in-house `tiyat` tokenizer mode.

## Directory Structure
- `src/main/cpp/lib`: Core `llama.cpp` and wrapper files (Synced).
- `src/main/cpp/jni.cpp`: The JNI bridge connecting Kotlin to the C++ core.
- `src/main/cpp/CMakeLists.txt`: Build configuration for Android NDK.

## Architecture Support

The library builds for four ABIs by default:

- **`arm64-v8a`**: Includes specialized targets for `dotprod` and `i8mm` (Int8 Matmul) acceleration.
- **`x86_64`**: Full support for modern desktop-class mobile processors.
- **`armeabi-v7a`** / **`x86`**: 32-bit ABIs, built with the portable generic target (`librnllama.so`).
  `ggml-cpu/arch` only ships optimized sources for the 64-bit archs, so these use the
  generic build and are noticeably slower; they exist for widest device coverage.

To cut build time, restrict the ABIs per machine:

```bash
./gradlew :llamaCpp:assembleDebug -PnativeArchitectures=arm64-v8a,x86_64
```

### Notes

- Because the native build compiles `llama.cpp` into several LTO-enabled targets per ABI,
  build parallelism is capped (`org.gradle.workers.max=2` in `gradle.properties`,
  `LLAMA_JOBS=2` in `CMakeLists.txt`). Raise them on a machine with plenty of RAM.
- Gradle 8.14.3 runs on JDK 8..24 only. `gradle/gradle-daemon-jvm.properties` pins the
  daemon to a supported toolchain so a newer JDK (e.g. the JDK 25 bundled with recent
  Android Studio) does not break project import.

## Custom Patches
If you need to modify the core `llama.cpp` behavior, it is recommended to apply your changes via the sync script or by modifying the `jni.cpp` bridge to maintain a clean upgrade path.
