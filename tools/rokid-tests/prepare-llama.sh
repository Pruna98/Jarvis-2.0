#!/usr/bin/env bash
# Apply the pinned Android module config used in CI, using the app NDK.
set -euo pipefail
cd "$(dirname "$0")/../.."
file=app/src/main/cpp/llama.cpp/examples/llama.android/lib/build.gradle.kts
test -f "$file" || { echo "Initialize the pinned llama.cpp submodule first." >&2; exit 1; }
workflow="$(grep -l 'Configure pinned llama.cpp Android library' .github/workflows/* | head -1)"
test -n "$workflow"
tmp="$(mktemp)"
trap 'rm -f "$tmp"' EXIT
awk '/cat > app\/src\/main\/cpp\/llama.cpp\/examples\/llama.android\/lib\/build.gradle.kts/{copy=1; next} copy && /^ *EOF *$/{exit} copy{sub(/^          /,""); print}' "$workflow" >"$tmp"
grep -q 'compileSdk = 36' "$tmp"
sed -i '/compileSdk = 36/a    ndkVersion = "29.0.14206865"' "$tmp"
cat "$tmp" >"$file"
