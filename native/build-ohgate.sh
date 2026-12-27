#!/usr/bin/env bash
# Builds the ohgate probe (M0 of docs/NATIVE-RUNTIME.md): a static aarch64 Android program.
# Usage: native/build-ohgate.sh [output-dir]      (default: native/ohgate/build, ignored by git)
# Needs an Android NDK (r26+): set ANDROID_NDK_HOME, or have an SDK with ndk/ installed.
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
out="${1:-$here/ohgate/build}"

find_ndk() {
  if [ -n "${ANDROID_NDK_HOME:-}" ] && [ -d "$ANDROID_NDK_HOME" ]; then printf '%s\n' "$ANDROID_NDK_HOME"; return 0; fi
  if [ -n "${ANDROID_NDK_ROOT:-}" ] && [ -d "$ANDROID_NDK_ROOT" ]; then printf '%s\n' "$ANDROID_NDK_ROOT"; return 0; fi
  local sdk v
  for sdk in "${ANDROID_HOME:-}" "${ANDROID_SDK_ROOT:-}" "${LOCALAPPDATA:-}/Android/Sdk" "$HOME/Android/Sdk" "$HOME/Library/Android/sdk" "/usr/local/lib/android/sdk"; do
    [ -n "$sdk" ] && [ -d "$sdk/ndk" ] || continue
    v="$(ls "$sdk/ndk" | sort -V | tail -n 1)"
    if [ -n "$v" ]; then printf '%s\n' "$sdk/ndk/$v"; return 0; fi
  done
  return 1
}

ndk="$(find_ndk || true)"
if [ -z "$ndk" ]; then
  echo "build-ohgate: Android NDK not found. Set ANDROID_NDK_HOME or install an NDK under <sdk>/ndk/." >&2
  exit 1
fi
prebuilt="$(ls -d "$ndk"/toolchains/llvm/prebuilt/* | head -n 1)"
cc="$prebuilt/bin/clang"
if [ ! -x "$cc" ]; then
  echo "build-ohgate: clang not found at $cc" >&2
  exit 1
fi

mkdir -p "$out"
"$cc" --target=aarch64-linux-android28 -static -O2 -Wall -Wextra -fno-stack-protector -s \
  -ffunction-sections -fdata-sections -Wl,--gc-sections -Wl,-z,max-page-size=16384 \
  -o "$out/ohgate" "$here/ohgate/ohgate.c"
echo "build-ohgate: built $out/ohgate with $("$cc" --version | head -n 1)"
ls -l "$out/ohgate"