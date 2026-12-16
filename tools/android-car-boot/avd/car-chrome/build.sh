#!/bin/bash
# 仅构建资源覆盖层，签名使用仓库已有的 AVD 测试密钥。
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd -P)"
acb="$(cd "$here/../.." && pwd -P)"
root="$(cd "$acb/../.." && pwd -P)"
sdk="$ANDROID_SDK_ROOT"
tools="$sdk/build-tools/34.0.0"
build="$acb/build/car-chrome"
[ -x "$tools/aapt2" ] && [ -x "$tools/apksigner" ]
[ -f "$sdk/platforms/android-34/android.jar" ]
[ -x "$JAVA_HOME/bin/java" ]
mkdir -p "$build"
"$tools/aapt2" compile --dir "$here/res" -o "$build/resources.zip"
"$tools/aapt2" link -o "$build/overlay-unaligned.apk" \
    -I "$sdk/platforms/android-34/android.jar" \
    --manifest "$here/AndroidManifest.xml" --min-sdk-version 28 --target-sdk-version 28 \
    --auto-add-overlay "$build/resources.zip"
"$tools/zipalign" -f 4 "$build/overlay-unaligned.apk" "$build/overlay-unsigned.apk"
PSA_AVD_STOREPASS=$(awk -F'"' '/^[[:space:]]*storePassword = / {print $2; exit}' "$root/app/build.gradle.kts")
PSA_AVD_KEYPASS=$(awk -F'"' '/^[[:space:]]*keyPassword = / {print $2; exit}' "$root/app/build.gradle.kts")
[ -n "$PSA_AVD_STOREPASS" ] && [ -n "$PSA_AVD_KEYPASS" ]
export PSA_AVD_STOREPASS PSA_AVD_KEYPASS
"$tools/apksigner" sign --ks "$root/app/keystore.jks" --ks-key-alias bandwa \
    --ks-pass env:PSA_AVD_STOREPASS --key-pass env:PSA_AVD_KEYPASS \
    --out "$build/psa-avd-car-chrome.apk" "$build/overlay-unsigned.apk"
unset PSA_AVD_STOREPASS PSA_AVD_KEYPASS
"$tools/apksigner" verify "$build/psa-avd-car-chrome.apk"
printf 'Built %s\n' "$build/psa-avd-car-chrome.apk"
