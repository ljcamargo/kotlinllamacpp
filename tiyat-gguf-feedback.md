# Feedback on tiyat-arch1-alpha-Q4_K_M.gguf

We hit a load failure with this file and dug into whether the GGUF itself is
consistent with what a `gpt2`-architecture loader expects. Below is what we found
and what we'd like you to check. Everything here is about the **file**, not about
any specific runtime — a correct GGUF should load in any compliant loader.

Short version: **the bias tensors are not the problem** (an earlier report
suggested they were — they are correct and required). The most likely cause is a
**missing required tensor/key or a wrong shape** elsewhere. A single
`llama-cli -m tiyat-arch1-alpha-Q4_K_M.gguf` run would name the culprit exactly.

---

## 1. The bias tensors are expected — please do NOT remove them

An earlier report suggested the export carries biases that a GPT-2 loader "never
creates a tensor for": `attn_qkv.bias`, `attn_output.bias`, `ffn_up.bias`,
`ffn_down.bias`, plus the norm biases and `output_norm.bias`.

That is not correct. A standard GPT-2 loader **does** create and require all of
them. Standard GPT-2 has biases on every projection and every LayerNorm, and a
loader that skips them would produce wrong output. So:

- These tensors are correct and should stay.
- They are not "unused extras" — they are consumed by the forward pass.
- A loader that ignored them would silently produce garbage, so they are also
  worth keeping for cross-loader correctness, not just for one runtime.

Please don't drop them on the strength of that earlier report.

## 2. What we'd actually suspect

With every bias present and correctly shaped, the failure is more likely one of
these. All are checkable inside the file with `gguf-dump` / `gguf-py`:

**a) A missing required key.** For `general.architecture = gpt2`, a loader reads
`gpt2.attention.layer_norm_epsilon` as a required key. If that key is absent the
load aborts before any tensor is touched. Worth confirming it exists, alongside
`gpt2.context_length`, `gpt2.embedding_length`, `gpt2.block_count`,
`gpt2.feed_forward_length` and `gpt2.attention.head_count`.

**b) A missing required tensor.** A GPT-2 loader expects exactly this set:
`token_embd`, `position_embd`, `output_norm`, `output`, and per block
`attn_norm`, `attn_qkv`, `attn_output`, `ffn_norm`, `ffn_up`, `ffn_down` — each
with its `.weight`, and with `.bias` for every one of them (see §1). If one is
absent the load fails with a "missing tensor" error naming it.

**c) A wrong shape, especially on a bias vector.** The weight matrices were
checked and look right, but the bias vectors are the easiest thing to get wrong
and were not listed. Expected, for `n_embd = 768`, `n_ff = 3072`, `n_vocab = 64000`,
`n_ctx = 918`:

| tensor | shape |
| --- | --- |
| `token_embd.weight` | `[768, 64000]` |
| `position_embd.weight` | `[768, 918]` |
| `output_norm.weight` / `output_norm.bias` | `[768]` |
| `output.weight` | `[768, 64000]` |
| `blk.N.attn_norm.weight` / `.bias` | `[768]` |
| `blk.N.attn_qkv.weight` | `[768, 2304]` |
| `blk.N.attn_qkv.bias` | `[2304]` |
| `blk.N.attn_output.weight` | `[768, 768]` |
| `blk.N.attn_output.bias` | `[768]` |
| `blk.N.ffn_norm.weight` / `.bias` | `[768]` |
| `blk.N.ffn_up.weight` | `[768, 3072]` |
| `blk.N.ffn_up.bias` | `[3072]` |
| `blk.N.ffn_down.weight` | `[3072, 768]` |
| `blk.N.ffn_down.bias` | `[768]` |

A `ffn_up.bias` written as `[768]` instead of `[3072]`, for example, is a hard
dimension error at load time. Worth a programmatic pass over all of them.

**d) The mixed quantisation.** Q4_K for the body with a Q5_0 `token_embd` is
legal and not itself a problem — we mention it only so a `gguf-dump` pass can
confirm every tensor's type is one the loader supports at that shape.

## 3. The check that would settle it

We can't run a desktop CLI on the file from where we are. One command from your
side would name the exact failing stage:

```bash
llama-cli   -m tiyat-arch1-alpha-Q4_K_M.gguf -p "hello" -n 8
llama-bench -m tiyat-arch1-alpha-Q4_K_M.gguf -p 1 -n 1
```

The manifest lists this gate (llama-bench) as not run. It prints the real error in
plain text — either a `missing tensor 'X'` or the tensor that failed a dimension
check — and would have caught this before publishing. That one line closes the
question.

## 4. A smaller note

The export is `general.architecture = gpt2` with `tokenizer.ggml.pre = tiyat`.
That combination is fine — a pre-tokenizer name is tokenizer metadata, unrelated
to whether the model graph loads. So the load failure, if it reproduces on a
stock CLI, is a graph/key/tensor issue, not a tokenizer one.

## 5. What we'd like from this

1. Run the `llama-cli` / `llama-bench` command above and share the log line.
2. If it reports a missing tensor or key → add it to the export.
3. If it reports a shape mismatch → re-check the shapes in §2, especially the
   bias vectors.
4. Keep the bias tensors as they are — they are correct.
