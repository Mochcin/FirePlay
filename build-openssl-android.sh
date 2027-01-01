#!/bin/bash
set -euo pipefail

# Build the exact OpenSSL version used by the vendored headers and link it
# statically into the API 25 armeabi-v7a receiver.
ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
VERSION=3.1.8
SHA256=d319da6aecde3aa6f426b44bbf997406d95275c5c59ab6f6ef53caaa079f456f
ARCHIVE="$ROOT/openssl-$VERSION.tar.gz"
SOURCE="$ROOT/openssl-$VERSION"

if [[ -z "${ANDROID_NDK_ROOT:-${ANDROID_NDK_HOME:-}}" ]]; then
    if [[ -z "${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}" ]]; then
        echo "Set ANDROID_NDK_ROOT or ANDROID_SDK_ROOT before building." >&2
        exit 1
    fi
    SDK="${ANDROID_SDK_ROOT:-$ANDROID_HOME}"
    ANDROID_NDK_ROOT="$SDK/ndk/27.3.13750724"
fi
export ANDROID_NDK_ROOT="${ANDROID_NDK_ROOT:-${ANDROID_NDK_HOME:-}}"
export ANDROID_NDK_HOME="$ANDROID_NDK_ROOT"

case "$(uname -s)" in
    Linux*) HOST_TAG=linux-x86_64 ;;
    Darwin*) HOST_TAG=darwin-x86_64 ;;
    MINGW*|MSYS*|CYGWIN*) HOST_TAG=windows-x86_64 ;;
    *) echo "Unsupported build host: $(uname -s)" >&2; exit 1 ;;
esac
TOOLCHAIN="$ANDROID_NDK_ROOT/toolchains/llvm/prebuilt/$HOST_TAG/bin"
if [[ ! -d "$TOOLCHAIN" ]]; then
    echo "NDK toolchain not found: $TOOLCHAIN" >&2
    exit 1
fi
export PATH="$TOOLCHAIN:$PATH"
export CFLAGS="${CFLAGS:-} -fPIC"

if [[ ! -f "$ARCHIVE" ]]; then
    curl -fL "https://www.openssl.org/source/old/3.1/openssl-$VERSION.tar.gz" -o "$ARCHIVE"
fi
echo "$SHA256  $ARCHIVE" | sha256sum -c -

if [[ ! -f "$SOURCE/Configure" ]]; then
    tar -xzf "$ARCHIVE" -C "$ROOT"
fi
PREFIX="$ROOT/openssl-api25-stage"
cd "$SOURCE"
./Configure android-arm -D__ANDROID_API__=25 no-shared no-tests no-engine no-dso --prefix="$PREFIX"
make -j"$(getconf _NPROCESSORS_ONLN 2>/dev/null || echo 4)" build_libs
make install_dev

ABI_DIR="$ROOT/third_party/android_openssl/ssl_3/armeabi-v7a"
HEADER_DIR="$ROOT/third_party/android_openssl/ssl_3/include/openssl"
mkdir -p "$ABI_DIR" "$HEADER_DIR"
cp "$PREFIX/lib/libcrypto.a" "$ABI_DIR/libcrypto.a"
cp -a "$PREFIX/include/openssl/." "$HEADER_DIR/"
echo "Built OpenSSL $VERSION for armeabi-v7a API 25: $ABI_DIR/libcrypto.a"
