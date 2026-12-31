#!/bin/sh
# Before unpack, refuse to merge a legacy wizard tree with dpkg files.
set -eu
case "$1" in install|upgrade) ;; *) exit 0 ;; esac
root="${DPKG_ROOT:-}"
dir="$root/opt/jAER"
stop() {
    echo "jAER: existing unmanaged installation at $1. Back it up and move it aside before retrying. Nothing was migrated." >&2
    exit 1
}
[ ! -L "$dir" ] || stop "$dir"
if [ -e "$dir" ]; then
    [ -d "$dir" ] || stop "$dir"
    if [ "$1" = upgrade ]; then
        [ ! -L "$dir/.jaer-packaged-install" ] &&
            grep -qx deb "$dir/.jaer-packaged-install" || stop "$dir"
        if [ -f "$dir/.install4j/i4jparams.conf" ]; then
            grep -q 'mediaSetId="45"' "$dir/.install4j/i4jparams.conf" || stop "$dir"
        fi
    else
        # Old releases could leave just this marker behind after purge.
        for entry in "$dir"/* "$dir"/.[!.]* "$dir"/..?*; do
            [ ! -L "$entry" ] || stop "$dir"
            [ -e "$entry" ] || continue
            [ "$entry" = "$dir/.jaer-packaged-install" ] && [ -f "$entry" ] &&
                grep -qx deb "$entry" || stop "$dir"
        done
    fi
fi
for file in /usr/bin/jaer /usr/bin/jaer-migrate /usr/lib/jaer/legacy-link /usr/lib/jaer/update; do
    if [ -e "$root$file" ] || [ -L "$root$file" ]; then
        [ "$1" = upgrade ] && dpkg-query --admindir="$root/var/lib/dpkg" -L jaer | grep -Fxq "$file" || stop "$file"
    fi
done
