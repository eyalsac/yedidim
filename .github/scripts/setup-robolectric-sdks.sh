#!/usr/bin/env bash
set -euo pipefail
out=${1:?Usage: setup-robolectric-sdks.sh directory}
mkdir -p "$out"
root=https://repo.maven.apache.org/maven2/org/robolectric/android-all-instrumented
install_jar() {
  local version="$1" checksum="$2" file="android-all-instrumented-$1.jar"
  if ! (cd "$out" && test -f "$file" && printf '%s  %s\n' "$checksum" "$file" | sha256sum --quiet -c -); then
    curl --fail --silent --show-error --location --retry 2 --retry-max-time 90 --connect-timeout 10 --max-time 65 "$root/$version/$file" -o "$out/$file.part"
    (cd "$out" && printf '%s  %s\n' "$checksum" "$file.part" | sha256sum -c -)
    mv -- "$out/$file.part" "$out/$file"
  fi
}
# Robolectric 4.14.1 uses API 29 for the tests and API 35 for app resources.
install_jar 10-robolectric-5803371-i7 700fb3bb88ff346969b955241b86d2f55d395488bf5df1e8eddfbd003980c78a
install_jar 15-robolectric-12650502-i7 33c2d7cc4186d4605269d5d411fa1818972c5b30a9f70bfbbd3d430b076af52f
