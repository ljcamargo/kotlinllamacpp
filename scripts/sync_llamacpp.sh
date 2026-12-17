#!/bin/bash -e

# =============================================================================
# llama.cpp upstream sync — STAGING ONLY, NON-DESTRUCTIVE
# =============================================================================
#
# This script does NOT touch llamaCpp/src/main/cpp/lib.
#
# It copies the upstream sources (from a local cui-llama.rn clone) into a
# timestamped staging directory, so a human can DIFF and REVIEW before anything
# in the real tree is replaced.
#
# Why: the synced tree is vendored code that also carries local patches. An
# unattended overwrite can silently drop those patches, or drag in upstream API
# changes that break jni.cpp. This is deliberately a thinking task, not an
# automatic one. See AGENTS.md for the full review procedure.
#
# Usage:
#   ./scripts/sync_llamacpp.sh
#
# Then follow the checklist printed at the end (and in AGENTS.md).
# =============================================================================

ROOT_DIR=$(pwd)
TEMP_DIR="$ROOT_DIR/temp_cui_llama_rn"
TARGET_DIR="$ROOT_DIR/llamaCpp/src/main/cpp/lib"
STAMP=$(date +%Y%m%d-%H%M%S)
STAGE_DIR="$ROOT_DIR/build/llamacpp-sync/$STAMP"

if [ ! -d "$TEMP_DIR" ]; then
    echo "Error: temp_cui_llama_rn directory not found."
    echo "Clone the upstream fork next to the repo first, e.g.:"
    echo "  git clone https://github.com/Vali-98/cui-llama.rn temp_cui_llama_rn"
    exit 1
fi

echo "Staging upstream sources into: $STAGE_DIR"
mkdir -p "$STAGE_DIR"

# Copy core files (including .hpp)
cp "$TEMP_DIR"/cpp/*.h "$STAGE_DIR"/
cp "$TEMP_DIR"/cpp/*.hpp "$STAGE_DIR"/
cp "$TEMP_DIR"/cpp/*.c "$STAGE_DIR"/
cp "$TEMP_DIR"/cpp/*.cpp "$STAGE_DIR"/

# Copy subdirectories
mkdir -p "$STAGE_DIR/common"
cp -r "$TEMP_DIR"/cpp/common/* "$STAGE_DIR/common/"

mkdir -p "$STAGE_DIR/tools/mtmd"
cp -r "$TEMP_DIR"/cpp/tools/mtmd/* "$STAGE_DIR/tools/mtmd/"

mkdir -p "$STAGE_DIR/ggml-cpu"
cp -r "$TEMP_DIR"/cpp/ggml-cpu/* "$STAGE_DIR/ggml-cpu/"

mkdir -p "$STAGE_DIR/nlohmann"
cp -r "$TEMP_DIR"/cpp/nlohmann/* "$STAGE_DIR/nlohmann/"

# If there are models directory (sometimes used for templates)
if [ -d "$TEMP_DIR/cpp/models" ]; then
    cp -r "$TEMP_DIR"/cpp/models "$STAGE_DIR/"
fi

echo
echo "=== Upstream staged at: $STAGE_DIR ==="
echo "=== Current synced tree: $TARGET_DIR ==="
echo
echo "NOTHING WAS MODIFIED. Now review the diff by hand:"
echo
echo "  diff -ru $TARGET_DIR $STAGE_DIR | less"
echo "  # or, to see only which files changed:"
echo "  diff -rq $TARGET_DIR $STAGE_DIR"
echo
echo "Recommended procedure (also in AGENTS.md):"
echo "  1. Review the diff. Expect upstream API changes; jni.cpp may need fixing."
echo "  2. List the local patches and check they still apply:"
echo "       ls llamaCpp/patches/*.patch"
echo "       for p in llamaCpp/patches/*.patch; do git apply --check \"\$p\" || echo \"NEEDS REGEN: \$p\"; done"
echo "  3. If satisfied, replace the tree deliberately:"
echo "       rm -rf $TARGET_DIR/* && cp -r $STAGE_DIR/. $TARGET_DIR/"
echo "  4. Re-apply each patch: git apply llamaCpp/patches/*.patch"
echo "  5. Build every ABI: ./gradlew :llamaCpp:assembleDebug"
echo "  6. Commit the sync and patch changes together, in one reviewable commit."
echo
echo "Sync staged successfully (no files were overwritten)."
