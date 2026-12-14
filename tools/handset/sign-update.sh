#!/usr/bin/env bash
# Run only from a trusted terminal, after reviewing and building the unsigned APK.
# Gradle and the agent are not invoked by this script.
set -euo pipefail
if [[ $# != 6 ]]; then
    echo 'Usage: sign-update.sh BUILD_TOOLS BASELINE.apk UNSIGNED.apk PRIVATE.p12 ALIAS OUTPUT.apk' >&2
    exit 2
fi
tools=$1 baseline=$2 unsigned=$3 store=$4 alias=$5 output=$6
[[ ! -e "$output" && -r "$baseline" && -r "$unsigned" && -r "$store" ]]
[[ -x "$tools/apksigner" && -x "$tools/zipalign" && -x "$tools/aapt2" ]]
cert() {
    "$tools/apksigner" verify --print-certs "$1" |
        awk '/^Signer #[0-9]+ certificate SHA-256 digest:/ {print $NF}' | sort -u
}
pkg() { "$tools/aapt2" dump badging "$1" | awk -F"'" '/^package: / {print $2, $4}'; }
expected=$(cert "$baseline")
[[ -n "$expected" ]]
read -r old_package old_version <<<"$(pkg "$baseline")"
read -r new_package new_version <<<"$(pkg "$unsigned")"
[[ "$old_package" == "$new_package" && "$old_package" == com.jarvis.ai ]]
[[ "$old_version" =~ ^[0-9]+$ && "$new_version" =~ ^[0-9]+$ ]]
(( new_version > old_version ))
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
"$tools/zipalign" -P 16 -f 4 "$unsigned" "$tmp/aligned.apk"
# apksigner prompts for the keystore password. Do not pipe secrets through the agent.
"$tools/apksigner" sign --ks "$store" --ks-type PKCS12 --ks-key-alias "$alias" --out "$tmp/signed.apk" "$tmp/aligned.apk"
actual=$(cert "$tmp/signed.apk")
if [[ "$expected" != "$actual" ]]; then
    echo 'Signing certificate differs from baseline; nothing was exported.' >&2
    exit 1
fi
[[ "$(pkg "$tmp/signed.apk")" == "$new_package $new_version" ]]
cp --no-clobber -- "$tmp/signed.apk" "$output"
echo 'Verified package, higher version and matching certificate. Installation is not yet verified.'
