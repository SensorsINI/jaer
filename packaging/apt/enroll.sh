#!/usr/bin/env bash
# Finalize an install4j package without executing its maintainer scripts.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
deb=$(realpath "$1")
key=$(realpath "$2")
out=$(realpath -m "$3")
[[ "$deb" != "$out" && ! -e "$out" ]]
[[ $(dpkg-deb -f "$deb" Package) == jaer && $(dpkg-deb -f "$deb" Architecture) == amd64 ]]
root=$(mktemp -d)
trap 'rm -rf "$root"' EXIT
umask 022
dpkg-deb -R "$deb" "$root"
cd "$root"
[[ ! -e usr/share/jaer-apt ]]
install -Dm644 "$key" usr/share/keyrings/jaer-archive-keyring.gpg
install -Dm644 "$here/jaer.sources" usr/share/jaer-apt/jaer.sources
# install4j ends each script with exit 0. Run our isolated hook before its body.
for script in postinst postrm; do
    file=DEBIAN/$script
    grep -qx '#!/bin/sh' "$file"
    {
        head -1 "$file"
        cat "$here/$script.inc"
        echo
        tail -n +2 "$file"
    } > "$file.new"
    sh -n "$file.new"
    chmod 755 "$file.new"
    mv "$file.new" "$file"
done
find . -path ./DEBIAN -prune -o -type f -print0 | LC_ALL=C sort -z | xargs -0r md5sum | sed 's|  \./|  |' > DEBIAN/md5sums
sed -i "s/^Installed-Size:.*/Installed-Size: $(du -sk --exclude=DEBIAN . | cut -f1)/" DEBIAN/control
dpkg-deb --root-owner-group -Zxz -z3 --build . "$out"
