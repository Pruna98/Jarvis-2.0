#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
javac --release 11 -d "$tmp" app/src/main/java/dev/rokidbridge/*.java tools/rokid-tests/*.java
java -cp "$tmp" WireTest
java -cp "$tmp" DirectCredentialsTest
