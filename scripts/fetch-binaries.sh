#!/usr/bin/env bash
# 拉取运行时依赖的二进制（不纳入版本库，避免仓库体积与许可证问题）
#
#   jniLibs/arm64-v8a/libmagpie.so    ← yetone/magpie-releases 的 magpie-cli-android-arm64
#   jniLibs/arm64-v8a/libmagpiebun.so ← oven-sh/bun 的 bun-linux-aarch64-android.zip 中的 bun
#
# 用法：
#   ./scripts/fetch-binaries.sh                 # 取各自最新
#   MAGPIE_VERSION=v0.1.6064 ./scripts/fetch-binaries.sh
#   BUN_VERSION=bun-v1.4.2 ./scripts/fetch-binaries.sh
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$ROOT/app/src/main/jniLibs/arm64-v8a"
mkdir -p "$OUT"

MAGPIE_REPO="${MAGPIE_REPO:-yetone/magpie-releases}"
BUN_REPO="${BUN_REPO:-oven-sh/bun}"

api() { curl -fsSL -H "Accept: application/vnd.github+json" -H "User-Agent: magpie-app" "$1"; }

if [ -z "${MAGPIE_VERSION:-}" ]; then
  MAGPIE_VERSION="$(api "https://api.github.com/repos/$MAGPIE_REPO/releases/latest" \
    | python3 -c 'import json,sys; print(json.load(sys.stdin)["tag_name"])')"
fi
echo "==> magpie $MAGPIE_VERSION"
curl -fL --retry 3 -o "$OUT/libmagpie.so" \
  "https://github.com/$MAGPIE_REPO/releases/download/$MAGPIE_VERSION/magpie-cli-android-arm64"
chmod 600 "$OUT/libmagpie.so"

if [ -z "${BUN_VERSION:-}" ]; then
  BUN_VERSION="$(api "https://api.github.com/repos/$BUN_REPO/releases/latest" \
    | python3 -c 'import json,sys; print(json.load(sys.stdin)["tag_name"])')"
fi
echo "==> bun $BUN_VERSION"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
curl -fL --retry 3 -o "$TMP/bun.zip" \
  "https://github.com/$BUN_REPO/releases/download/$BUN_VERSION/bun-linux-aarch64-android.zip"
unzip -q -o "$TMP/bun.zip" -d "$TMP"
BUN_BIN="$(find "$TMP" -type f -name bun | head -1)"
[ -n "$BUN_BIN" ] || { echo "压缩包里没找到 bun"; exit 1; }
cp "$BUN_BIN" "$OUT/libmagpiebun.so"
chmod 600 "$OUT/libmagpiebun.so"

echo
echo "完成："
ls -lh "$OUT"
echo
echo "提示：这两个文件不进版本库（见 .gitignore），构建前先跑一次本脚本。"
