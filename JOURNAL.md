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

## tiyat model load failure — resolved (0.5.2)

A real-world investigation worth keeping. An in-house model
(`tiyat-arch1-alpha-Q4_K_M.gguf`) failed to load on device with
`unable to load model: 248` and no other information.

**What actually fixed it (0.5.1/0.5.2):** adding the native logging bridge and a
real error message. The reporter confirmed both `useMmap=false` and
`useMmap=true` load successfully on 0.5.2 — so the load itself was never
actually broken in the way it appeared; **the failure was invisible, not
fatal.** The original cause is still unknown, and the reporter said as much:
"I still don't know the original cause, only that it's gone."

**Lesson (the important one):** if the library cannot tell you *why* something
failed, a genuine problem and a report-with-no-detail look identical. Fix the
observability before chasing the bug. Two of the three things that made this
solvable were pure diagnostics:

- `llama.cpp`'s `llama_log_set` / `lm_ggml_log_set` were never called, so its
  loader output went to a stderr nobody sees on Android. Bridging them to logcat
  (tag `llama`) is what turned an opaque failure into a diagnosable one. **Do
  not remove this bridge.**
- `load()` had no error callback, so a failed load produced no observable
  outcome at all. `failed: (String) -> Unit` fixes that.
- `unable to load model: <n>` was printing a `dup()`'d file descriptor (the
  FD-as-path trick in `jni.cpp` stores the fd number in `model.path`), not an
  error code. This is also why the number changed with `n_ctx`.

**Why we were wrong about the GGUF.** Our first instinct was that the model file
was malformed. It wasn't — the maintainers verified all 149 tensors and shapes
and loaded it in stock `llama.cpp`. We proposed two hypotheses on the file
(`TENSOR_NOT_REQUIRED` missing biases) before reading the loader source, which
actually *does* create those biases as required tensors. Reading llama.cpp's
`llm_load_tensors` costs less than guessing about the file.

**The mmap hypothesis did not pan out.** We suspected `use_mmap=false` + the fd
read path was the culprit, since the maintainers had validated the file on
desktop (mmap on). Their test showed both paths load fine. `useMmap` is still a
useful parameter to keep, but it was not the bug.

### Two open issues reported against 0.5.2 (in our code, not yet fixed)

1. **`nextToken` checks `params.n_ctx` (unpadded), not the context's real
   `n_ctx`.** llama.cpp pads `n_ctx` up to a multiple of 256 in
   `llama-context.cpp` (`cparams.n_ctx = LM_GGML_PAD(cparams.n_ctx, 256)`), so
   asking for 918 gives a real context of 1024. But `rn-completion.cpp`'s
   `nextToken` tests `embd.size() >= parent_ctx->params.n_ctx` — i.e. against
   **918**, the requested value, not 1024, the actual one. For this model that
   meant `context full, n_ctx: 918, tokens: 918` reported on the very first
   decode step after a 6-token prompt. It still generates (the padding means
   there is room), but the check is inconsistent with reality. The fix is to
   compare against `parent_ctx->n_ctx` (set from `llama_n_ctx(ctx)`) or the
   context's real value, not the raw request.

2. **`ctx_shift` is false**, so a long prompt on a small-context model cannot
   slide. `common.h` defaults `ctx_shift = false`, and `common.cpp` disables it
   anyway when the KV cache cannot shift — which is the case here. This is
   llama.cpp's own default, not something we set; but with a 918-token model it
   means anything over ~900 tokens hits the limit. Worth documenting or making
   configurable.

### Useful data point for the next person

A failing load is *not* always a broken file. In this case the file was
perfect and so was the runtime; only the reporting was broken. When we reach
for a hypothesis next time, check what the library can actually *observe* first
— a load that silently produces nothing is indistinguishable from a load that
fails for an unknown reason.
