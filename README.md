# Kotlin-LlamaCpp

### Implementing GGUF Local Inference into Android Devices with EASE

[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](https://opensource.org/licenses/MIT)

**Native AI inference for Android devices**

Run GGUF models directly on your Android device with optimized performance and zero cloud dependency!

This library provides Kotlin bindings for [llama.cpp](https://github.com/ggerganov/llama.cpp), designed specifically for native Android applications. It leverages modern hardware capabilities to bring efficient large language model inference and multimodal support to mobile devices.

[![ko-fi](https://www.ko-fi.com/img/githubbutton_sm.svg)](https://ko-fi.com/P5P6149YRQ)

## Changelog
### v0.5.3 (Latest)
- **Fixed a premature "context full" warning.** The completion loop compared the token count against the *requested* `n_ctx`, but llama.cpp pads `n_ctx` up to a multiple of 256 — asking for 918 gives a real context of 1024. So a 918-context model logged `context full, n_ctx: 918, tokens: 918` on the first decode step after a 6-token prompt. The check now uses the context's actual size, matching the rest of the code.

### v0.5.2
- **`useMmap` is now a parameter** of `LlamaHelper.load(..., useMmap = false)`. Previously `use_mmap` was hardcoded to `false`, which forces llama.cpp down its file-descriptor read path. The default is unchanged, so no behaviour change for existing callers — but if a model fails to load, try `useMmap = true`: that path memory-maps the file and has been observed to succeed where the fd-read path fails.
- The sample app now passes a `failed` callback and surfaces the load error in its UI state.

### v0.5.1
- **ABI fix (important)**: 0.5.0 was published with only `arm64-v8a` because the publish was run with `-PnativeArchitectures=arm64-v8a`, which also filtered the AAR. 0.5.1 restores all four ABIs (`arm64-v8a`, `armeabi-v7a`, `x86_64`, `x86`). If you use an emulator or a 32-bit device, upgrade. The build now refuses to publish if that property is set.
- **Load failures are now observable**: `LlamaHelper.load()` has a new optional `failed: (String) -> Unit` callback. Previously a failed load emitted `LLMEvent.Error` to a flow nobody was subscribed to and never called back, so the caller hung indefinitely.
- **Real error messages**: model-load failures no longer log a meaningless "unable to load model: 248" (that number was a file descriptor, not an error code). The actual reason is now propagated from native code through `LLMEvent.Error`, the `failed` callback, and the `IllegalStateException` message.
- **Native logging bridged to logcat** (tag `llama`): llama.cpp's own output is now visible on-device, instead of going to a stderr nobody sees. This is what makes load failures diagnosable.
- **32-bit devices supported**: removed the `Only 64-bit architectures are supported` guard that rejected devices the 32-bit ABIs (added in 0.5.0) were meant to serve.
- **Docs**: `LlamaHelper.load()`'s parameter is a `content://` URI, not a filesystem path — now documented.

### v0.5.0
- **All ABIs**: Now builds for `arm64-v8a`, `armeabi-v7a`, `x86_64` and `x86` (was 64-bit only). 32-bit ABIs use the portable generic target. Override per machine with `-PnativeArchitectures=arm64-v8a,x86_64`.
- **Sampling Parameters**: `doCompletion` now honours `penalty_last_n`, `penalty_repeat`, `penalty_freq` and `penalty_present` (previously accepted but silently ignored).
- **In-house Tokenizer**: Added the `tiyat` pre-tokenizer mode, persisted as a patch across native syncs.
- **Build Modernization**: Gradle daemon pinned to JDK 17 (Gradle 8.14.3 does not run on JDK 25); NDK bumped to 30.0.14904198; build parallelism capped to avoid OOM on dev machines.
- **Tooling**: Native sync is now non-destructive — it stages upstream sources for diffing instead of overwriting the tree. See `AGENTS.md`.

### v0.4.0
- **Modernized Core**: Native codebase synchronized with the latest `llama.cpp` upstream (via `cui-llama.rn`).
- **Multimodal Support**: Full support for vision models (e.g., LLaVA) using `mmproj` files.
- **Improved File Handling**: Migrated to a robust File Descriptor (FD) passing mechanism, bypassing Android's scoped storage restrictions.
- **Architecture Support**: Optimized for 64-bit platforms (`arm64-v8a` and `x86_64`).
- **Real-time Streaming**: Enhanced JNI logic with robust UTF-8 buffering to prevent crashes during token generation.
- **UI State Feedback**: Improved `LlamaHelper` to provide immediate feedback during image analysis phases.

---

## Why On-Device AI?

Modern Android devices possess the power to run sophisticated AI models locally. Kotlin-LlamaCpp enables:

- **True On-Device AI**: Complete privacy, no internet required.
- **Hardware Acceleration**: Automatic utilization of CPU features (i8mm, dotprod) on ARM and x86.
- **Multimodal Capabilities**: Analyze images locally using multimodal projectors (`mmproj`).

---

## Getting Started

### 1. Installation

Add the dependency to your project's `build.gradle`:
```gradle
dependencies {
    implementation 'io.github.ljcamargo:llamacpp-kotlin:0.5.3'
}
```

### 2. Architecture: The `LlamaHelper` Pattern

For most use cases, it is recommended to manage the library within an Android **ViewModel**. This ensures that the engine's lifecycle is correctly tied to your UI while keeping heavy computations off the main thread.

The `LlamaHelper` class requires three main components to initialize:
1.  **`ContentResolver`**: Required to open local files via File Descriptors.
2.  **`CoroutineScope`**: The scope in which inference tasks will run.
3.  **`MutableSharedFlow<LLMEvent>`**: A reactive stream that emits status updates and generated tokens.

#### Recommended Setup in `MainViewModel.kt`
```kotlin
class MainViewModel(val contentResolver: ContentResolver) : ViewModel() {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    // 1. Flow to collect events from the engine
    private val _llmFlow = MutableSharedFlow<LlamaHelper.LLMEvent>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    // 2. StateFlow to hold the accumulated text for the UI
    private val _generatedText = MutableStateFlow("")
    val generatedText = _generatedText.asStateFlow()

    private val llamaHelper by lazy {
        LlamaHelper(contentResolver, scope, _llmFlow)
    }

    fun generate(prompt: String) {
        scope.launch {
            _generatedText.value = "" // Reset text
            llamaHelper.predict(prompt)
            
            // 3. Collect events and accumulate text
            _llmFlow.collect { event ->
                when (event) {
                    is LlamaHelper.LLMEvent.Ongoing -> {
                        _generatedText.value += event.word
                    }
                    is LlamaHelper.LLMEvent.Done -> { /* Stop loading indicators */ }
                    is LlamaHelper.LLMEvent.Error -> { /* Handle error */ }
                    else -> {}
                }
            }
        }
    }
}
```

---

## Handling Local Files (The URI Caveat)

On modern Android (11+), you cannot pass traditional file paths to native libraries due to Scoped Storage. You **must** use `content://` URIs and ensure you have persistent read access.

### Scenario A: User selects a model via File Picker
Use `registerForActivityResult` and explicitly request persistable permissions. Without this, the native engine will lose access to the file once the app restarts or the URI context changes.

**In your Activity/Fragment:**
```kotlin
private val modelPickerLauncher = registerForActivityResult(
    ActivityResultContracts.OpenDocument()
) { uri ->
    uri?.let {
        // CRITICAL: Gain long-term access to the file
        contentResolver.takePersistableUriPermission(
            it, Intent.FLAG_GRANT_READ_URI_PERMISSION
        )
        // Now you can pass uri.toString() to LlamaHelper.load()
        viewModel.loadModel(it.toString())
    }
}
```

### Scenario B: Loading a fixed model from App Storage
If your model is stored in your app's internal files directory, you can resolve its URI directly:
```kotlin
val file = File(context.filesDir, "my_model.gguf")
val modelUri = Uri.fromFile(file).toString()
llamaHelper.load(path = modelUri, contextLength = 2048) { id -> /* Loaded */ }
```

### Scenario C: Handling load failures

`load()` takes an optional `failed` callback. Use it — a model that fails to load
otherwise produces no observable outcome, and the caller waits forever.

```kotlin
llamaHelper.load(
    path = modelUri,
    contextLength = 2048,
    loaded = { id -> /* ready */ },
    failed = { reason -> /* show reason; it is also in LLMEvent.Error */ }
)
```

The `reason` string comes from llama.cpp itself, and llama.cpp's native log is
bridged to logcat under the tag `llama` — that tag is where to look when a model
will not load.

### Scenario D: `useMmap`

`load(..., useMmap = false)` is the default: llama.cpp reads the model through the
file descriptor we hand it, which is the path that works with Android's scoped
storage. `useMmap = true` makes it `mmap()` the file instead — a different code
path internally.

If a model fails to load with the default, **try `useMmap = true` before assuming
the file is bad**. The mmap path has been observed to succeed where the fd-read
path fails; if that happens, it is a bug in our fd handling, not a problem with
your GGUF.

---

## Usage Examples

### Basic Text Completion
```kotlin
// In your ViewModel
fun generateResponse(userPrompt: String) {
    llamaHelper.predict(userPrompt)
}

// In your UI (Jetpack Compose)
@Composable
fun SimpleChat(viewModel: MainViewModel) {
    // 4. Listen to the StateFlow (lifecycle-aware)
    val text by viewModel.generatedText.collectAsStateWithLifecycle()

    Column {
        Text(text = text) // Automatically updates as tokens arrive!
        Button(onClick = { viewModel.generate("Hello!") }) {
            Text("Generate")
        }
    }
}
```

### Multimodal (Image Analysis)
To analyze images, you must load a base model AND an `mmproj` projector file.
```kotlin
// 1. Initialization
llamaHelper.load(
    path = baseModelUri,
    contextLength = 4096,
    mmprojPath = mmprojUri // Provide the projector file here
) { id -> /* Multimodal Ready */ }

// 2. Inference with image
// Note: Per-prompt image injection. The helper automatically 
// handles File Descriptors for the image.
llamaHelper.predict(
    prompt = "What objects are in this photo?",
    imagePath = selectedImageUri 
)
```

---

## Deep Dive into the Demo App
For a complete working implementation, explore the following files in the [Demo App](app/src/main/java/org/nehuatl/sample):

1.  [`MainActivity.kt`](app/src/main/java/org/nehuatl/sample/MainActivity.kt): Shows how to implement the file pickers and handle persistable permissions.
2.  [`MainViewModel.kt`](app/src/main/java/org/nehuatl/sample/MainViewModel.kt): Demonstrates the clean integration of `LlamaHelper` with a reactive `StateFlow` UI.
3.  [`ChatScreen.kt`](app/src/main/java/org/nehuatl/sample/ChatScreen.kt): A full Jetpack Compose UI showing how to display inference progress, block inputs during analysis, and handle multimodal results.

## Native Code Maintenance
The native C++ core is synchronized with modernized `llama.cpp` forks. Syncing is a **manual, reviewed process** (it stages upstream sources for diffing — it does not overwrite the tree), because the synced code also carries local patches. Do not run it unattended. For instructions on how to update or rebuild the native components, see the [llamaCpp Library README](llamaCpp/README.md) and [AGENTS.md](AGENTS.md).

## Contributing & License
Contributions are welcome! Please feel free to submit a Pull Request. This project is licensed under the **MIT License**.

## Acknowledgments
Built upon the excellence of:
- [llama.cpp](https://github.com/ggerganov/llama.cpp) (Georgi Gerganov)
- [cui-llama.rn](https://github.com/Vali-98/cui-llama.rn) (Vali-98)
- [llama.rn](https://github.com/mybigday/llama.rn)
