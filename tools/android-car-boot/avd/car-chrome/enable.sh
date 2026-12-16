#!/bin/bash
# 只向显式指定的本机 AOSP AVD 应用屏幕尺寸。
set -euo pipefail
if [ "$#" -ne 2 ]; then
    echo "Usage: bash $0 <AVD name> <emulator serial>" >&2
    exit 1
fi
avd=$1
serial=$2
if [[ -n "${ADB_SERVER_SOCKET:-}${ANDROID_ADB_SERVER_ADDRESS:-}${ANDROID_ADB_SERVER_PORT:-}" ]]; then
    echo "This command requires the default local ADB server." >&2
    exit 1
fi
[[ $avd =~ ^[A-Za-z0-9._-]+$ && $serial =~ ^emulator-[0-9]{4}$ ]] || exit 1
port=${serial#emulator-}
[[ $port -ge 5554 && $port -le 5584 && $((port % 2)) -eq 0 ]] || exit 1
here="$(cd "$(dirname "$0")" && pwd -P)"
adb="$ANDROID_SDK_ROOT/platform-tools/adb"
apk="$here/../../build/car-chrome/psa-avd-car-chrome.apk"
[ -s "$apk" ] || { echo 'Build the resource overlay first.' >&2; exit 1; }
guest() { "$adb" -s "$serial" shell -n "$1" | tr -d '\r'; }
target=$("$adb" -s "$serial" emu avd name | tr -d '\r')
[ "$target" = "$(printf '%s\nOK' "$avd")" ] || { echo 'Wrong or unreachable AVD.' >&2; exit 1; }
[ "$(guest 'getprop ro.kernel.qemu; getprop ro.build.version.sdk; getprop ro.build.type; getprop sys.boot_completed')" = "$(printf '1\n28\nuserdebug\n1')" ]
case "$(guest 'getprop ro.build.fingerprint')" in
    *:userdebug/test-keys) ;;
    *) echo 'Expected the official AOSP userdebug test-key image.' >&2; exit 1 ;;
esac
if [ "$(guest 'wm size; wm density')" != "$(printf 'Physical size: 720x1920\nPhysical density: 213')" ]; then
    echo 'Set the isolated AVD natural panel to 720x1920, 213 dpi before running this script.' >&2
    exit 1
fi
hash=$(shasum -a 256 "$apk" | cut -d ' ' -f1)
installed=$(guest 'pm path com.bandwa.avd.carchrome' || true)
case "$installed" in
    package:/data/app/com.bandwa.avd.carchrome-*/base.apk)
        location=${installed#package:}
        if [[ $location =~ ^/data/app/com[.]bandwa[.]avd[.]carchrome-[A-Za-z0-9_=-]+/base[.]apk$ ]]; then
            guest_hash=$(guest "sha256sum '$location'" | cut -d ' ' -f1 || true)
        fi
        ;;
esac
if [ "${guest_hash:-}" != "$hash" ]; then
    "$adb" -s "$serial" install -r "$apk"
fi
guest 'cmd overlay enable --user 0 com.bandwa.avd.carchrome'
guest 'cmd overlay list --user 0' | grep -Fx '[x] com.bandwa.avd.carchrome'
guest 'settings put system accelerometer_rotation 0'
guest 'settings put system user_rotation 3'
echo 'Geometry enabled. Open the toolbox landscape activity to verify the actual content rectangle.'
