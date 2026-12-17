# Brief: test the tiyat model on 0.5.2 and report back

The tiyat GGUF has been independently validated and is **not** the problem. The
GGUF maintainers checked the published file (`sha256 8064cae5…3caa32`) and it
passes every structural check:

- required keys present (`gpt2.context_length=918`, `embedding_length=768`,
  `block_count=12`, `feed_forward_length=3072`, `attention.head_count=24`,
  `attention.layer_norm_epsilon=1e-6`)
- 149 tensors, 0 missing, 0 extra, 0 wrong shapes
- loads and generates in stock `llama.cpp` (`llama-bench`: ~260 t/s;
  `llama-completion`: produces output) with `n_ctx=918, n_batch=512, ngl=0`

So the load failure is on our side, in the runtime path. We have two changes in
0.5.2 to narrow it down. Please run the tests below and report the results.

---

## What changed in 0.5.2 that matters to this test

1. **`LlamaHelper.load()` now exposes `useMmap`** (default `false`, same as
   before). `use_mmap=false` makes llama.cpp read the model through the file
   descriptor we hand it. `use_mmap=true` makes it `mmap()` the file — **a
   different code path**. The GGUF maintainers validated the file with mmap on;
   our app has always had it off. This is the leading hypothesis.
2. **Load failures are now observable and carry a real reason** (0.5.1).
   Previously a failed load hung forever with no callback. Now:
   - `load(..., failed = { reason -> ... })` fires with a message
   - `LLMEvent.Error(message)` is emitted on the shared flow
   - `IllegalStateException` from context init includes the reason
3. **llama.cpp's own log is bridged to logcat** (0.5.1), tag **`llama`**.
   This is where the actual "which stage failed" line will be.

---

## Test 1 — load with the default (`useMmap = false`)

```kotlin
llamaHelper.load(
    path = contentUri,          // must be a content:// URI, not a filesystem path
    contextLength = 918,        // the model's own context_length
    loaded = { id -> Log.i("T", "LOADED context=$id") },
    failed = { reason -> Log.e("T", "FAILED: $reason") }
)
```

## Test 2 — load with `useMmap = true`

Same call, add `useMmap = true`. Nothing else changes.

**What we most want to know: does Test 2 succeed where Test 1 fails?** That single
result decides the next step.

---

## How to capture the log

Both tests only matter with the logs attached. Before running:

```bash
adb logcat -c                                          # clear
adb logcat llama:V LlamaHelper:V RNLlama:V RNLLAMA_ANDROID_JNI:V '*:S' > tiyat-load.log &
```

Then run the test, then stop the capture. From the app side you should already
see, in this order:

- `RNLlama: Using n_parallel: 1 ...` (we are past config parsing)
- `` llama `` tag — llama.cpp's own output. **This is the important one.**
- on failure, `RNLlama` / `LlamaHelper` line with the reason, or the `failed`
  callback firing

Please send the whole file, not a filtered excerpt. If it's long, the `llama` tag
lines are what we need most.

---

## What to report back

1. **Test 1 result**: loaded, or failed — and if failed, the exact `reason` string
   and the `llama` tag lines around it.
2. **Test 2 result**: same.
3. **Device details**: `Build.SUPPORTED_ABIS[0]`, Android version, model. (The ABI
   matters; 0.5.1 restored all four, so a 32-bit device should now work too.)
4. **Where the model file lives** — is it from a file picker (`content://` with a
   persisted URI grant), app internal storage, or somewhere else? This matters
   because it decides whether our `detachFd()` is even getting a valid fd.

---

## What the likely answers mean

| Outcome | Meaning |
| --- | --- |
| Test 1 fails, Test 2 succeeds | The bug is in our fd-read / non-mmap path. We'll audit the `detachFd → dup → fdopen(dup(...))` chain. `useMmap = true` is a usable workaround meanwhile. |
| Both fail, same reason | Not the mmap path. The `llama` tag lines will name the failing stage — send them and we'll dig in. |
| Both succeed | Something changed between 0.5.1 and 0.5.2 (e.g. the 0.5.1 logging bridge). We'd want the log to see what was different. |

---

## Things NOT to change while testing

- Don't resize or re-export the GGUF. It's confirmed correct — changing it would
  break a working file.
- Don't use a filesystem path for `path`. It must be a `content://` URI (the
  parameter is badly named; we've documented this, but it will throw
  `Cannot open model URI` if you pass a path).
- Don't lower `contextLength` to "make it easier" — set it to `918` (the model's
  own `context_length`). Failures we've seen were identical at 512 and 918, and
  the stock tools validated at 918.
- Don't change the ABI filters or `-PnativeArchitectures` — 0.5.2 contains all
  four ABIs.

---

## What we already know is **not** the cause

- The bias tensors (`attn_qkv.bias`, `attn_output.bias`, `ffn_up.bias`,
  `ffn_down.bias`, the norm biases). They are correct and required. The earlier
  suggestion that they were "extra" was wrong.
- `output.bias` being absent. The model's output layer has `use_bias=False`, and
  llama.cpp treats `output.bias` as optional.
- The `tiyat` pre-tokenizer name. Our vendor tree recognises it (patched), and
  the stock CLI loads the file without any pre-tokenizer complaint.
- Quantisation of `token_embd`. It's Q4_K, normal for `llama-quantize` output.
- Tensor shapes — all 149 verified correct.
