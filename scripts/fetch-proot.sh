#!/usr/bin/env bash
# Fetches the pinned Termux proot binary and its two runtime libraries and packages them as
# Android native libraries in app/src/main/jniLibs/arm64-v8a/:
#
#   libproot.so          proot itself (bin/proot)            -> run from nativeLibraryDir
#   libproot-loader.so   proot's guest loader (libexec/proot/loader) -> staged to files/linux/proot/loader
#   libtalloc.so         libtalloc.so.2.6.0                  -> staged to files/linux/lib/libtalloc.so.2
#   libandroid-shmem.so  libandroid-shmem.so                 -> staged to files/linux/lib/libandroid-shmem.so
#
# Android only extracts files named lib*.so from the APK into nativeLibraryDir, which is the one
# place the app may execute from, so proot's pieces are renamed here. The checksums match
# app/src/main/java/com/amity/app/core/AmityConfig.java; bump both together.
set -euo pipefail

VERSION="5.1.107.106"
TALLOC_VERSION="2.6.0"
SHMEM_VERSION="0.7"

POOL="https://packages-cf.termux.dev/apt/termux-main/pool/main"
PROOT_DEB="proot_${VERSION}_aarch64.deb"
PROOT_SHA="0ac16044ed235e085e9f18ad834ae96220ef46d60a81449b60a65aa18de7c5fa"
TALLOC_DEB="libtalloc_${TALLOC_VERSION}_aarch64.deb"
TALLOC_SHA="9e1a28ccd53d96cf3f45ee51275f006f642cada4ee551dc38a1a96d4978d753d"
SHMEM_DEB="libandroid-shmem_${SHMEM_VERSION}_aarch64.deb"
SHMEM_SHA="0da3a24d558b93c92bcf8d611e0826a99ff96e396b148e6cdf33b47c47c57ff6"

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$ROOT/app/src/main/jniLibs/arm64-v8a"
CACHE="${TMPDIR:-/tmp}/amity-proot-${VERSION}"
mkdir -p "$CACHE" "$OUT"

for tool in curl tar xz sha256sum; do
  if ! command -v "$tool" >/dev/null 2>&1; then
    echo "fetch-proot.sh needs '$tool' (install curl, tar and xz-utils)" >&2
    exit 1
  fi
done

fetch() { # url sha256 file
  local url="$1" want="$2" file="$3"
  if [ ! -f "$file" ] || ! echo "$want  $file" | sha256sum -c --status -; then
    echo "Downloading $url"
    curl -fL --retry 3 --retry-delay 2 -A "Amity-build/0.3" -o "$file.part" "$url"
    mv "$file.part" "$file"
  fi
  if ! echo "$want  $file" | sha256sum -c --status -; then
    echo "SHA-256 mismatch for $file (expected $want)" >&2
    rm -f "$file"
    exit 1
  fi
}

# Extracts only the named members (paths as they appear inside the .deb's data.tar.xz), so
# unrelated docs and symlinks in the packages are never touched.
extract() { # deb destdir member...
  local deb="$1" dest="$2"
  shift 2
  rm -rf "$dest"
  mkdir -p "$dest"
  if command -v ar >/dev/null 2>&1; then
    ar p "$deb" data.tar.xz | tar -xJ -C "$dest" "$@"
  else
    # No binutils ar (for example Git Bash): read the ar container with python instead.
    local py
    py="$(command -v python3 || command -v python || true)"
    if [ -z "$py" ]; then
      echo "fetch-proot.sh needs 'ar' (binutils) or python3 to unpack $deb" >&2
      exit 1
    fi
    "$py" - "$deb" <<'PY' | tar -xJ -C "$dest" "$@"
import sys
data = open(sys.argv[1], 'rb').read()
if data[:8] != b'!<arch>\n':
    sys.exit('not an ar archive: ' + sys.argv[1])
p = 8
while p + 60 <= len(data):
    name = data[p:p + 16].decode('ascii', 'replace').strip()
    size = int(data[p + 48:p + 58].decode('ascii').strip())
    if name.startswith('data.tar'):
        sys.stdout.buffer.write(data[p + 60:p + 60 + size])
        break
    p += 60 + size + (size & 1)
else:
    sys.exit('no data.tar member in ' + sys.argv[1])
PY
  fi
}

fetch "$POOL/p/proot/$PROOT_DEB" "$PROOT_SHA" "$CACHE/$PROOT_DEB"
fetch "$POOL/libt/libtalloc/$TALLOC_DEB" "$TALLOC_SHA" "$CACHE/$TALLOC_DEB"
fetch "$POOL/liba/libandroid-shmem/$SHMEM_DEB" "$SHMEM_SHA" "$CACHE/$SHMEM_DEB"

TERMUX="data/data/com.termux/files/usr"

extract "$CACHE/$PROOT_DEB" "$CACHE/proot" \
  "./$TERMUX/bin/proot" "./$TERMUX/libexec/proot/loader"
extract "$CACHE/$TALLOC_DEB" "$CACHE/talloc" "./$TERMUX/lib/libtalloc.so.2.6.0"
extract "$CACHE/$SHMEM_DEB" "$CACHE/shmem" "./$TERMUX/lib/libandroid-shmem.so"

install -m 0755 "$CACHE/proot/$TERMUX/bin/proot" "$OUT/libproot.so"
install -m 0755 "$CACHE/proot/$TERMUX/libexec/proot/loader" "$OUT/libproot-loader.so"
install -m 0644 "$CACHE/talloc/$TERMUX/lib/libtalloc.so.2.6.0" "$OUT/libtalloc.so"
install -m 0644 "$CACHE/shmem/$TERMUX/lib/libandroid-shmem.so" "$OUT/libandroid-shmem.so"

echo "Packaged proot $VERSION into $OUT:"
ls -l "$OUT/libproot.so" "$OUT/libproot-loader.so" "$OUT/libtalloc.so" "$OUT/libandroid-shmem.so"
