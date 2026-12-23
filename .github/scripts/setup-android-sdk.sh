#!/usr/bin/env bash
set -euo pipefail

sdk=${1:?Give the isolated SDK directory}
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT

fetch() {
  local archive=$1 digest=$2 file="$tmp/$1"
  curl --fail --silent --show-error --location --retry 2 --max-time 120 \
    "https://dl.google.com/android/repository/$archive" --output "$file"
  printf '%s  %s\n' "$digest" "$file" | sha256sum --check
}

fetch platform-35_r02.zip 0988cacad01b38a18a47bac14a0695f246bc76c1b06c0eeb8eb0dc825ab0c8e0
fetch build-tools_r35_linux.zip bd3a4966912eb8b30ed0d00b0cda6b6543b949d5ffe00bea54c04c81e1561d88
fetch platform-tools_r37.0.4-linux.zip dc3b78d8707b2163a510bc6a4715315e7735df71282d5112544fceeb96ad9ec8

mkdir -p -- "$sdk/platforms" "$sdk/build-tools"
unzip -q "$tmp/platform-35_r02.zip" -d "$sdk/platforms"
unzip -q "$tmp/build-tools_r35_linux.zip" -d "$tmp/build-tools"
mv -- "$tmp/build-tools/android-15" "$sdk/build-tools/35.0.0"
unzip -q "$tmp/platform-tools_r37.0.4-linux.zip" -d "$sdk"
test -s "$sdk/platforms/android-35/android.jar"
test -x "$sdk/build-tools/35.0.0/apksigner"
"$sdk/build-tools/35.0.0/aapt" version
