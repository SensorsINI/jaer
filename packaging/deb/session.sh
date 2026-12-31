#!/bin/bash
# Add to the unpacked package. Only the user service edits desktop settings.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
cd "${1:?Expected unpacked jAER package}"
grep -qx 'Package: jaer' DEBIAN/control
install -Dm644 "$here/jaer-migrate.service" usr/lib/systemd/user/jaer-migrate.service
# Run after the .desktop file is available. Launching jAER is the fallback
# on desktops without a running systemd user manager.
grep -qx 'chmod 644 /usr/share/applications/jaer.desktop' DEBIAN/postinst
cat > DEBIAN/session.inc <<'END'
if [ -z "${DPKG_ROOT:-}" ] && command -v deb-systemd-helper >/dev/null; then
    if deb-systemd-helper --user was-enabled jaer-migrate.service; then
        deb-systemd-helper --user enable jaer-migrate.service >/dev/null || :
    fi
    if [ -d /run/systemd/system ] && command -v deb-systemd-invoke >/dev/null; then
        deb-systemd-invoke --user daemon-reload || :
        deb-systemd-invoke --user start jaer-migrate.service || :
    fi
fi
END
sed -i '/^chmod 644 \/usr\/share\/applications\/jaer.desktop$/r DEBIAN/session.inc' DEBIAN/postinst
cat > DEBIAN/session.inc <<'END'
if [ "$1" = purge ] && [ -z "${DPKG_ROOT:-}" ] && command -v deb-systemd-helper >/dev/null; then
    deb-systemd-helper --user purge jaer-migrate.service >/dev/null || :
fi
END
sed -i '1r DEBIAN/session.inc' DEBIAN/postrm
rm DEBIAN/session.inc
