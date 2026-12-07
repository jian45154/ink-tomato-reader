#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
: "${sdk:?Set ANDROID_SDK_ROOT to an Android SDK with android-34 and build-tools 34.0.0}"
tools="$sdk/build-tools/34.0.0"
platform="$sdk/platforms/android-34/android.jar"
ndk="${ANDROID_NDK_HOME:-$sdk/ndk/27.2.12479018}"
compiler="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
jdk="${JAVA_HOME:+$JAVA_HOME/bin/}"
out="$PWD/build"
signing_config="${PAPER_RELEASE_SIGNING_CONFIG:-${XDG_CONFIG_HOME:-$HOME/.config}/paper-reader/release-signing.env}"
if [[ ! -f "$signing_config" ]]; then
    printf 'Missing release signing config: %s\nCopy release-signing.env.example there and set a strong password.\n' \
        "$signing_config" >&2
    exit 1
fi
config_mode="$(stat -c '%a' "$signing_config")"
if (( (8#$config_mode & 077) != 0 )); then
    printf 'Signing config permissions are too open: %s (run chmod 600)\n' "$signing_config" >&2
    exit 1
fi
# The local, mode-600 config is trusted shell input and must never be committed.
# shellcheck source=/dev/null
source "$signing_config"
key="${PAPER_RELEASE_KEYSTORE:-${XDG_CONFIG_HOME:-$HOME/.config}/paper-reader/paper-reader-release.p12}"
key_alias="${PAPER_RELEASE_KEY_ALIAS:-paper-reader-release}"
store_password="${PAPER_RELEASE_STORE_PASSWORD:-}"
key_password="${PAPER_RELEASE_KEY_PASSWORD:-$store_password}"
if [[ -z "$store_password" || -z "$key_password" ]]; then
    printf 'Release signing passwords are missing from %s\n' "$signing_config" >&2
    exit 1
fi
mkdir -p "$out"
work="$(mktemp -d "$out/.work.XXXXXX")"
trap 'rm -r -- "$work"' EXIT
mkdir -p "$work/classes" "$work/dex" "$work/assets" "$work/gen"
cp -R assets/. "$work/assets/"
cp LICENSE "$work/assets/GPL-3.0.txt"
npm --prefix full-text ci --ignore-scripts --no-audit --no-fund
node full-text/build.mjs "$work/assets/full-text.js"
for dependency in openfanqie buffer base64-js ieee754; do
    cp "full-text/node_modules/$dependency/LICENSE" "$work/assets/$dependency-LICENSE.txt"
done
quickjs_archive="${PAPER_QUICKJS_ARCHIVE:-$out/.quickjs-2025-09-13-2.tar.xz}"
if [[ ! -f "$quickjs_archive" ]]; then
    curl --fail --silent --show-error --location --max-time 60 \
        https://bellard.org/quickjs/quickjs-2025-09-13-2.tar.xz -o "$work/quickjs.tar.xz"
    mv "$work/quickjs.tar.xz" "$quickjs_archive"
fi
sha256sum -c --status <<<"996c6b5018fc955ad4d06426d0e9cb713685a00c825aa5c0418bd53f7df8b0b4  $quickjs_archive"
quickjs="$work/quickjs"
mkdir -p "$quickjs"
tar -xf "$quickjs_archive" -C "$quickjs" --strip-components=1
cp "$quickjs/LICENSE" "$work/assets/quickjs-LICENSE.txt"
build_native() {
    local abi="$1" target="$2"
    mkdir -p "$work/lib/$abi"
    "$compiler/${target}28-clang" -shared -fPIC -O2 -D_GNU_SOURCE -DCONFIG_VERSION='"2025-09-13"' \
        -I"$quickjs" full-text/native.c "$quickjs"/{quickjs,dtoa,libregexp,libunicode,cutils}.c \
        -lm -Wl,-z,max-page-size=16384 -Wl,--strip-all -o "$work/lib/$abi/libpaper_text.so"
}
build_native arm64-v8a aarch64-linux-android
build_native armeabi-v7a armv7a-linux-androideabi
build_native x86_64 x86_64-linux-android
"$tools/aapt2" compile --dir res -o "$work/resources.zip"
"$tools/aapt2" link -I "$platform" -A "$work/assets" --manifest AndroidManifest.xml --java "$work/gen" -o "$work/resources.apk" "$work/resources.zip"
mapfile -t sources < <(find src "$work/gen" -name '*.java' | sort)
"${jdk}javac" --release 8 -encoding UTF-8 -classpath "$platform" -d "$work/classes" "${sources[@]}"
"${jdk}jar" cf "$work/classes.jar" -C "$work/classes" .
"$tools/d8" --min-api 28 --lib "$platform" --output "$work/dex" "$work/classes.jar"
cp "$work/resources.apk" "$work/unsigned.apk"
(cd "$work/dex" && "${jdk}jar" uf "$work/unsigned.apk" classes.dex)
(cd "$work" && "${jdk}jar" uf unsigned.apk lib)
"$tools/zipalign" -f 4 "$work/unsigned.apk" "$work/aligned.apk"
if [[ ! -f "$key" ]]; then
    if [[ -f "${key}.paper-reader-cert-sha256" ]]; then
        printf 'Release keystore is missing; restore the original signing key from backup: %s\n' "$key" >&2
        exit 1
    fi
    mkdir -p "$(dirname "$key")"
    chmod 700 "$(dirname "$key")"
    (
        umask 077
        "${jdk}keytool" -genkeypair -storetype PKCS12 -keystore "$key" \
            -storepass "$store_password" -keypass "$key_password" \
            -alias "$key_alias" -keyalg RSA -keysize 3072 -validity 10000 \
            -dname 'CN=Paper Reader Release,O=Paper Reader,C=US'
    )
fi
chmod 600 "$key"
key_fingerprint="$("${jdk}keytool" -exportcert -alias "$key_alias" -keystore "$key" \
    -storepass "$store_password" | sha256sum | cut -d ' ' -f 1)"
fingerprint_file="${key}.paper-reader-cert-sha256"
if [[ -f "$fingerprint_file" ]]; then
    expected_fingerprint="$(<"$fingerprint_file")"
    if [[ "$key_fingerprint" != "$expected_fingerprint" ]]; then
        printf 'Release signing certificate changed. Restore the original keystore; refusing to create an incompatible APK.\n' >&2
        exit 1
    fi
else
    printf '%s\n' "$key_fingerprint" > "$fingerprint_file"
    chmod 600 "$fingerprint_file"
fi
"$tools/apksigner" sign --ks "$key" --ks-pass "pass:$store_password" \
    --ks-key-alias "$key_alias" --key-pass "pass:$key_password" \
    --out "$work/paper-reader.apk" "$work/aligned.apk"
"$tools/apksigner" verify "$work/paper-reader.apk"
mv "$work/paper-reader.apk" "$out/paper-reader.apk"
echo "$out/paper-reader.apk"
