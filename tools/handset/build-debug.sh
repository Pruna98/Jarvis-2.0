#!/usr/bin/env bash
# Run in the Android Harness terminal for a reviewed checkout.
set -euo pipefail
cd "$(dirname "$0")/../.."
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
command -v java >/dev/null || { echo 'Missing Java in Harness terminal' >&2; exit 2; }
command -v gradle >/dev/null || { echo 'Missing Gradle 8.13 in Harness terminal' >&2; exit 2; }
[[ -n "$sdk" && -r "$sdk/platforms/android-36/android.jar" ]] ||
    { echo 'ANDROID_HOME must contain SDK platform 36' >&2; exit 2; }
[[ -x "$sdk/cmake/3.31.6/bin/cmake" && -d "$sdk/ndk/29.0.14206865" ]] ||
    { echo 'Need CMake 3.31.6 and an NDK 29.0.14206865 toolchain that runs on the handset' >&2; exit 2; }
"$sdk/cmake/3.31.6/bin/cmake" --version
bash tools/rokid-tests/prepare-llama.sh
unset JARVIS_KEYSTORE_FILE KEYSTORE_PASSWORD KEY_ALIAS KEY_PASSWORD
gradle --no-daemon --max-workers=2 :app:testDebugUnitTest :app:assembleDebug
test -s app/build/outputs/apk/debug/app-debug.apk
echo 'Built: app/build/outputs/apk/debug/app-debug.apk (runtime acceptance still pending)'
