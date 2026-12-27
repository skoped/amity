#!/usr/bin/env bash
# Fetch the pinned QEMU engine release and copy the pieces Amity packages.
#
# Usage: scripts/fetch-engine.sh [--force]
# Writes:
#   app/src/main/jniLibs/arm64-v8a/libqemu-system-aarch64.so
#   app/src/main/assets/qemu/keymaps/...
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
VERSION="0.2.1"
URL="https://github.com/OakHerculesTurkey/Qemu_Android/releases/download/v${VERSION}/qemu-11.1.3-android-arm64-v8a.tar.gz"
SHA256="d0cb12a06a2481b674e229c7d12f32eb8d776fca5b79e3fc47ff2ce97c2d29cf"
BIN_OUT="${ROOT}/app/src/main/jniLibs/arm64-v8a/libqemu-system-aarch64.so"
MAPS_OUT="${ROOT}/app/src/main/assets/qemu/keymaps"
FORCE="${1:-}"

if [[ "${FORCE}" != "--force" && -f "${BIN_OUT}" && -f "${MAPS_OUT}/en-us" ]]; then
  echo "QEMU engine already present; pass --force to re-fetch."
  exit 0
fi

CACHE="${AMITY_ENGINE_CACHE:-${TMPDIR:-/tmp}/amity-engine-${VERSION}}"
mkdir -p "${CACHE}"

if [[ -x "${CACHE}/bin/qemu-system-aarch64" && -f "${CACHE}/.verified" ]]; then
  echo "Using verified engine cache at ${CACHE}"
else
  if [[ ! -f "${CACHE}/engine.tar.gz" ]]; then
    echo "Downloading QEMU ${VERSION} from ${URL}"
    curl -fL --retry 3 --retry-delay 5 -o "${CACHE}/engine.tar.gz.part" "${URL}"
    mv "${CACHE}/engine.tar.gz.part" "${CACHE}/engine.tar.gz"
  fi
  echo "${SHA256}  ${CACHE}/engine.tar.gz" | sha256sum -c -
  rm -rf "${CACHE}/bin" "${CACHE}/share"
  # Run tar from inside the cache so Windows/Git-Bash paths (C:/...) are not
  # mistaken for a remote host by GNU tar.
  (cd "${CACHE}" && tar -xzf engine.tar.gz --strip-components=1)
  touch "${CACHE}/.verified"
fi

if [[ ! -f "${CACHE}/bin/qemu-system-aarch64" ]]; then
  echo "error: engine archive did not contain bin/qemu-system-aarch64" >&2
  exit 1
fi
if [[ ! -f "${CACHE}/share/qemu/keymaps/en-us" ]]; then
  echo "error: engine archive did not contain share/qemu/keymaps/en-us" >&2
  exit 1
fi

mkdir -p "$(dirname "${BIN_OUT}")" "${MAPS_OUT}"
cp -f "${CACHE}/bin/qemu-system-aarch64" "${BIN_OUT}"
rm -rf "${MAPS_OUT}"
mkdir -p "${MAPS_OUT}"
cp -R "${CACHE}/share/qemu/keymaps/." "${MAPS_OUT}/"

echo "Copied QEMU engine:"
ls -l "${BIN_OUT}"
echo "Keymap files: $(find "${MAPS_OUT}" -type f | wc -l) (en-us: $(wc -c < "${MAPS_OUT}/en-us") bytes)"
