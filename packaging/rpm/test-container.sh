#!/usr/bin/env bash
# Disposable package smoke test. No host USB bus, display, home or credentials.
set -euo pipefail
[[ $# == 1 && -f $1 ]]
docker run --rm -i -v "$(realpath "$1"):/tmp/jaer.rpm:ro" fedora:latest bash -seu <<'FEDORA'
dnf -y install /tmp/jaer.rpm desktop-file-utils
rpm -q jaer
rpm -V jaer
desktop-file-validate /usr/share/applications/jaer.desktop
test -x /usr/bin/jaer
test -f /opt/jAER/dist/jAER.jar
grep -qx rpm /opt/jAER/.jaer-packaged-install
test ! -e /etc/apt/sources.list.d/jaer.sources
test ! -e /usr/bin/jaer-migrate
/opt/jAER/jre/bin/java -version
for binary in /opt/jAER/jre/bin/java /opt/jAER/jre/lib/libawt_xawt.so; do
    LD_LIBRARY_PATH=/opt/jAER/jre/lib/server ldd "$binary" > /tmp/linked
    cat /tmp/linked
    if grep -q 'not found' /tmp/linked; then exit 1; fi
done
dnf -y remove jaer
test ! -e /opt/jAER/jaer
test ! -L /usr/bin/jaer
test ! -e /usr/share/applications/jaer.desktop
FEDORA
