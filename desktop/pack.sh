#!/bin/sh
# Builds the folder of Sumika for Windows: dist/Sumika with the EXE, a small Java runtime and the extension host.
# Another folder can be given, for when that one is in use: sh pack.sh dist/next
# Needs JAVA_HOME (JDK 17) and, on the PATH, cargo, the MinGW tools and Python 3.10 or later.
set -e
cd "$(dirname "$0")"
[ -f video/libmpv-2.dll ] && [ -f video/LICENSE.mpv.txt ] || { echo "video/libmpv-2.dll or its licence is missing: see the README"; exit 1; }
out=${1:-dist/Sumika}
# The compiler writes the place of every source file into the program: without this, the folders and name of who builds it.
w() { cygpath -w "$1" 2>/dev/null || echo "$1"; }
us=$(printf '\037')
export CARGO_ENCODED_RUSTFLAGS="--remap-path-prefix=$(w "${CARGO_HOME:-$HOME/.cargo}")=cargo$us--remap-path-prefix=$(w "${RUSTUP_HOME:-$HOME/.rustup}")=rust$us--remap-path-prefix=$(w "$(cd .. && pwd)")=sumika"
# The same for the libraries in C.
export CC_SHELL_ESCAPED_FLAGS=1 CFLAGS="'-ffile-prefix-map=$(w "$(cd .. && pwd)")=sumika' '-ffile-prefix-map=$(w "${CARGO_HOME:-$HOME/.cargo}")=cargo'"
(cd host && ./gradlew :app:dist -q) &
java=$!
(cd native && cargo build --release -j 6) &
native=$!
(cd app && cargo build --release -j 6)
wait $java
wait $native
rm -rf "$out"
mkdir -p "$out"
# java.desktop: pictures some sources put back together. jdk.charsets and localedata: sites and dates in other languages.
"$JAVA_HOME/bin/jlink" --add-modules java.base,java.desktop,java.logging,java.management,java.naming,java.net.http,java.sql,java.xml,jdk.charsets,jdk.crypto.ec,jdk.localedata,jdk.unsupported,jdk.zipfs \
    --strip-debug --no-header-files --no-man-pages --compress=2 --output "$out/runtime"
cp -r host/app/build/dist/lib "$out/host"
# WebP and JavaScript for extensions: loaded by the host, inside its container.
cp native/target/release/sumika_native.dll "$out/host/"
cp app/target/release/sumika.exe "$out/Sumika.exe"
# Opens Windows' own browser for the "are you human?" check; read only then.
loader=$(cd app && cargo metadata --format-version 1 --locked | sed 's/.*"manifest_path":"\([^"]*webview2-com-sys-[^"]*\)Cargo.toml".*/\1/; s/\\\\/\//g')
cp "$loader/x64/WebView2Loader.dll" "$out/"
# The video engine and its shaders: see the README.
cp -r video "$out/video"
cp ../LICENSE "$out/LICENSE.txt"
# Stops here if a library has no licence, or one nobody has looked at yet.
python notices.py . "$out"
# Nothing of this computer's folders may be left in it.
if grep -rlaiF -e "$(w "$HOME")" -e "$(cygpath -m "$HOME" 2>/dev/null || echo "$HOME")" "$out"; then
    echo "these files name the folder of whoever built them"
    exit 1
fi
du -sh "$out" "$out"/*

iscc=$(command -v "${ISCC:-ISCC.exe}" || command -v ISCC.exe || command -v ISCC || command -v iscc || true)
if [ -z "$iscc" ]; then
    echo "Inno Setup not found. Set ISCC or put ISCC.exe on PATH to build the installer."
    exit 0
fi
version=$(sed -n 's/^pub(crate) const VERSION: \&str = "\([^"]*\)";$/\1/p' app/src/main.rs)
[ -n "$version" ] || { echo "Cannot read VERSION from main.rs"; exit 1; }
release=$(printf '%s' "$version" | tr '(' '-' | tr -d ')')
numbers=$(printf '%s' "${version%%(*}" | awk -F '[.]' '{printf "%d.%d.%d.0", $1, $2, $3}')
MSYS2_ARG_CONV_EXCL='*' "$iscc" "/DAppVersion=$version" "/DReleaseName=$release" \
    "/DFileVersion=$numbers" "/DSourceFolder=$(w "$(cd "$out" && pwd)")" installer/sumika.iss
