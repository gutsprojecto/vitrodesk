#!/bin/sh
# Downloads libghostty-vt for Android, the terminal core, as pinned in
# modules/termix-terminal/ghostty.lock.json. Needed once before the first build.
set -eu
module=$(cd "$(dirname "$0")/../modules/termix-terminal" && pwd)
pinned() { sed -n "s/.*\"$1\": \"\([^\"]*\)\".*/\1/p" "$module/ghostty.lock.json"; }
url=$(pinned url)
sum=$(pinned sha256)
dest=${1:-$module/android/vendor}
[ "$(cat "$dest/.sha256" 2>/dev/null)" = "$sum" ] && exit 0

tmp=$(mktemp)
trap 'rm -f "$tmp"' EXIT
curl -fsSL -o "$tmp" "$url"
echo "$sum  $tmp" | sha256sum -c - >/dev/null
rm -rf "$dest" && mkdir -p "$dest"
tar -xzf "$tmp" -C "$dest"
echo "$sum" > "$dest/.sha256"
