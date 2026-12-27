#!/usr/bin/env bash
# usage: build.sh <arm64 PingPimp binary> <signed apk> <version> <versionCode> <out.zip>
set -euo pipefail
[ $# -eq 5 ] || { sed -n 2p "$0" >&2; exit 64; }
src="$(cd "$(dirname "$0")" && pwd)"
stage="$(mktemp -d)"
trap 'rm -rf "$stage"' EXIT

cp -R "$src"/. "$stage"/
rm "$stage/build.sh"
sed -i "s/@VERSION@/$3/; s/@VERSION_CODE@/$4/" "$stage/module.prop"
mkdir -p "$stage/system/bin"
cp "$1" "$stage/system/bin/PingPimp"
cp "$2" "$stage/PingPimp.apk"
(cd "$stage" && sha256sum system/bin/PingPimp | cut -d' ' -f1 >binary.sha256)
(cd "$stage" && sha256sum PingPimp.apk | cut -d' ' -f1 >apk.sha256)

out="$(realpath -m "$5")"
mkdir -p "$(dirname "$out")"
rm -f "$out"
(cd "$stage" && zip -qr9 "$out" .)
