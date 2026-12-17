package org.nehuatl.llamacpp

import android.content.ContentResolver
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch

class LlamaHelper(
    val contentResolver: ContentResolver,
    val scope: CoroutineScope = CoroutineScope(Dispatchers.IO),
    val sharedFlow: MutableSharedFlow<LLMEvent>
) {

    private val llama by lazy { LlamaAndroid(contentResolver) }
    private var loadJob: Job? = null
    private var completionJob: Job? = null
    private var currentContext: Int? = null
    private var tokenCount = 0
    private var allText = ""

    /**
     * Load a GGUF model.
     *
     * @param path a `content://` URI (NOT a filesystem path) -- it is opened via
     *   [ContentResolver], so a real path fails with "Cannot open model URI".
     * @param contextLength context window size.
     * @param useMmap whether llama.cpp may memory-map the model file instead of
     *   reading it. Defaults to `false` (the historical behaviour).
     *
     *   With `false`, llama.cpp falls back to reading through the file descriptor
     *   we hand it, which is the path that works with Android's scoped storage.
     *   With `true`, it uses `mmap()` on the file -- a different code path
     *   internally, and one that has been observed to succeed where the
     *   fd-read path fails. If a model fails to load with the default, try
     *   `useMmap = true` before assuming the file is bad.
     * @param mmprojPath optional multimodal projector URI.
     * @param loaded called with the context id on success.
     * @param failed called with a human-readable reason when the load fails.
     *   Optional for backward compatibility, but **strongly** recommended: without
     *   it a failed load produces no observable outcome and the caller waits
     *   forever.
     */
    fun load(
        path: String,
        contextLength: Int,
        useMmap: Boolean = false,
        mmprojPath: String? = null,
        loaded: (Long) -> Unit,
        failed: (String) -> Unit = {}
    ) {
        currentContext?.let { id -> llama.releaseContext(id) }
        
        try {
            val modelUri = Uri.parse(path)
            Log.d("LlamaHelper", ">>> Opening model FD for URI: $modelUri")
            
            // Explicitly check readability
            contentResolver.openInputStream(modelUri)?.use { input ->
                val firstByte = input.read()
                val size = contentResolver.openFileDescriptor(modelUri, "r")?.use { it.statSize } ?: -1
                Log.d("LlamaHelper", ">>> Model is readable, first byte: $firstByte, size: $size")
            } ?: Log.e("LlamaHelper", ">>> Model is NOT readable via openInputStream")

            val modelPfd = contentResolver.openFileDescriptor(modelUri, "r")
                ?: throw IllegalArgumentException("Cannot open model URI: $modelUri")
            val modelFd = modelPfd.detachFd()
            Log.d("LlamaHelper", ">>> Model FD: $modelFd")

            val config = mutableMapOf<String, Any>(
                "model" to path,
                "model_fd" to modelFd,
                "use_mmap" to useMmap,
                "use_mlock" to false,
                "n_ctx" to contextLength,
                "embedding" to false,
                "n_batch" to 512,
                "n_threads" to 0,
                "n_gpu_layers" to 0,
                "vocab_only" to false,
                "lora" to "",
                "lora_scaled" to 1.0,
                "rope_freq_base" to 0.0,
                "rope_freq_scale" to 0.0
            )

            mmprojPath?.let {
                val mmUri = Uri.parse(it)
                Log.d("LlamaHelper", ">>> Opening mmproj FD for URI: $mmUri")
                val mmPfd = contentResolver.openFileDescriptor(mmUri, "r")
                if (mmPfd != null) {
                    val mmFd = mmPfd.detachFd()
                    config["mmproj_fd"] = mmFd
                    Log.d("LlamaHelper", ">>> Mmproj FD: $mmFd")
                }
            }

            loadJob = scope.launch {
                Log.d("LlamaHelper", ">>> will start llama context with config: $config")
                var failure: String? = null
                val result = try {
                    llama.startEngine(config) {
                        allText += it
                        tokenCount++
                        sharedFlow.tryEmit(LLMEvent.Ongoing(it, tokenCount))
                    }
                } catch (e: Exception) {
                    Log.e("LlamaHelper", "Engine start failed", e)
                    failure = e.message ?: e.javaClass.simpleName
                    null
                }

                if (result == null) {
                    val message = failure ?: "Model initialization failed"
                    sharedFlow.tryEmit(LLMEvent.Error(message))
                    // Without this the caller has no way to observe the failure:
                    // LLMEvent.Error is only seen by an already-subscribed collector,
                    // and `loaded` never fires. The load would hang the UI forever.
                    failed(message)
                    return@launch
                }

                val id = result["contextId"] ?: throw Exception("contextId not found in result map")
                currentContext = (id as Number).toInt()

                Log.d("LlamaHelper", ">>> Context loaded successfully with ID: $currentContext")
                sharedFlow.tryEmit(LLMEvent.Loaded(path))
                loaded(currentContext!!.toLong())
            }
        } catch (e: Exception) {
            val message = "Failed to open files: ${e.message}"
            Log.e("LlamaHelper", message, e)
            sharedFlow.tryEmit(LLMEvent.Error(message))
            failed(message)
        }
    }

    fun predict(prompt: String, imagePath: String? = null, partialCompletion: Boolean = true) {
        val context = currentContext ?: throw Exception("Model was not loaded yet")
        val startTime = System.currentTimeMillis()
        tokenCount = 0
        allText = ""
        
        val params = mutableMapOf<String, Any>(
            "prompt" to prompt,
            "emit_partial_completion" to partialCompletion,
        )
        
        imagePath?.let {
            try {
                val imgUri = Uri.parse(it)
                Log.d("LlamaHelper", ">>> Opening image FD for URI: $imgUri")
                contentResolver.openFileDescriptor(imgUri, "r")?.use { pfd ->
                    // Since we want to pass the FD to JNI, we should detach it if needed,
                    // but here we might be able to just pass the FD number if it stays open
                    // for the duration of the call.
                    // Actually, detachFd() is safer.
                    val imgFd = pfd.detachFd()
                    params["image_fds"] = listOf(imgFd)
                    Log.d("LlamaHelper", ">>> Image FD added to params: $imgFd")
                }
            } catch (e: Exception) {
                Log.e("LlamaHelper", "Failed to open image FD", e)
            }
        }

        completionJob = scope.launch {
            sharedFlow.tryEmit(LLMEvent.Started(prompt))
            llama.launchCompletion(
                id = context,
                params = params
            )
            val duration = System.currentTimeMillis() - startTime
            sharedFlow.tryEmit(LLMEvent.Done(allText, tokenCount, duration))
        }
    }

    fun stopPrediction() {
        val id = currentContext ?: return
        scope.launch {
            llama.stopCompletion(id)
        }
        completionJob?.cancel()
    }

    fun release() {
        currentContext?.let { id ->
            llama.releaseContext(id)
        }
        currentContext = null
    }

    fun abort() {
        loadJob?.cancel()
        stopPrediction()
    }

    sealed class LLMEvent {
        data class Loaded(val path: String) : LLMEvent()
        data class Started(val prompt: String) : LLMEvent()
        data class Ongoing(val word: String, val tokenCount: Int) : LLMEvent()
        data class Done(val fullText: String, val tokenCount: Int, val duration: Long) : LLMEvent()
        data class Error(val message: String) : LLMEvent()
    }
}
