if [ "$1" = configure ]; then
    (
        set -eu
        src="${DPKG_ROOT:-}/etc/apt/sources.list.d/jaer.sources"
        state="${DPKG_ROOT:-}/var/lib/jaer-apt"
        mkdir -p "$state" "$(dirname "$src")"
        # Never claim an existing admin-managed file or re-enable a deleted one.
        if [ ! -e "$src" ] && [ ! -L "$src" ]; then
            if [ -f "$state/saved" ]; then
                mv "$state/saved" "$src"
            elif [ ! -e "$state/initialized" ]; then
                install -m644 "${DPKG_ROOT:-}/usr/share/jaer-apt/jaer.sources" "$src"
                touch "$state/owned"
            fi
        fi
        touch "$state/initialized"
    )
    [ "$?" -eq 0 ] || exit 1
fi
