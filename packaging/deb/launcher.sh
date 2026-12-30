#!/bin/sh
# Both the desktop entry and the CLI use this launcher. Preserve all file arguments.
if [ -n "${DISPLAY:-}${WAYLAND_DISPLAY:-}" ] && [ "$(id -u)" != 0 ]; then
    /usr/bin/jaer-migrate --auto || echo 'Run jaer-migrate --gui to retry migration.' >&2
    export JAER_MIGRATION_CHECKED=1
fi
exec /opt/jAER/jaer "$@"
