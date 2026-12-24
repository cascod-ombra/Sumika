#!/bin/sh
# Builds the folder of Sumika for Windows: dist/Sumika with the EXE, a small Java runtime and the extension host.
# Needs JAVA_HOME (JDK 17) and, on the PATH, cargo, the MinGW tools and Python 3.10 or later.
set -e
cd "$(dirname "$0")"
[ -f video/libmpv-2.dll ] && [ -f video/LICENSE.mpv.txt ] || { echo "video/libmpv-2.dll or its licence is missing: see the README"; exit 1; }
out=dist/Sumika
(cd host && ./gradlew :app:dist -q) &
java=$!
(cd native && cargo build --release) &
native=$!
(cd app && cargo build --release)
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
du -sh "$out" "$out"/*
