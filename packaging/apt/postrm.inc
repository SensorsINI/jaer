case "$1" in
    remove|purge)
        state="${DPKG_ROOT:-}/var/lib/jaer-apt"
        src="${DPKG_ROOT:-}/etc/apt/sources.list.d/jaer.sources"
        if [ -f "$state/owned" ] && [ -f "$src" ] && [ ! -L "$src" ]; then
            if [ ! -e "$state/saved" ]; then
                mv "$src" "$state/saved" || exit 1
            fi
        fi
        if [ "$1" = purge ]; then
            rm -f "$state/saved" "$state/initialized" "$state/owned" || exit 1
            rmdir "$state" 2>/dev/null || :
        fi
        ;;
esac
