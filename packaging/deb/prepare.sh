#!/bin/bash
# Complete the install4j Linux archive before APT enrollment or checksumming.
set -euo pipefail
[[ $# == 1 && -f $1 ]] || { echo "Expected one Linux .deb" >&2; exit 1; }
deb=$(realpath "$1")
here=$(cd "$(dirname "$0")" && pwd)
[[ $(dpkg-deb -f "$deb" Package) == jaer && $(dpkg-deb -f "$deb" Architecture) == amd64 ]]
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
umask 022
dpkg-deb -R "$deb" "$work/root"
cd "$work/root"
# Fail before packaging if another application JAR could shadow this build.
app_jars=(opt/jAER/dist/*.[jJ][aA][rR])
[[ ${#app_jars[@]} == 1 && -f opt/jAER/dist/jAER.jar ]] || {
    echo "Expected only dist/jAER.jar in the application directory" >&2
    exit 1
}
grep -q 'mediaSetId="45"' opt/jAER/.install4j/i4jparams.conf
[[ -x opt/jAER/jaer && ! -e usr/bin/jaer && ! -e usr/bin/jaer-migrate ]]
# Refuse to discard new install4j logic if a future version introduces it.
if grep -q '[^[:space:]]' DEBIAN/preinst; then echo "Review nonempty preinst" >&2; exit 1; fi
install -m755 "$here/preinst.sh" DEBIAN/preinst
install -Dm755 "$here/launcher.sh" usr/bin/jaer
install -Dm755 "$here/jaer-migrate.py" usr/bin/jaer-migrate
install -Dm755 "$here/legacy-link.py" usr/lib/jaer/legacy-link
install -Dm755 "$here/jaer-update.py" usr/lib/jaer/update
# Let dpkg own the marker, including its removal. Keep desktop creation in
# postinst because older versions remove that file during postrm upgrade.
printf 'deb\n' > opt/jAER/.jaer-packaged-install
grep -qx 'Exec=/opt/jAER/jaer %U' DEBIAN/postinst
grep -Fxq 'Icon=/opt/jAER/SplashScreen.png' DEBIAN/postinst
sed -i -e 's|^Exec=/opt/jAER/jaer %U$|Exec=/usr/bin/jaer %U|' \
       -e 's|^Icon=/opt/jAER/SplashScreen\.png$|Icon=org.jaerproject.jaer|' \
       -e 's|Command:          /opt/jAER/jaer|Command:          /usr/bin/jaer|' \
       -e '/^printf .*\.jaer-packaged-install$/d' DEBIAN/postinst
grep -qx 'Exec=/usr/bin/jaer %U' DEBIAN/postinst
grep -q '^Depends: ' DEBIAN/control
sed -i 's/^Depends: .*/&, python3 (>= 3.10), python3-gi, gir1.2-gtk-3.0, gir1.2-packagekitglib-1.0, packagekit/' DEBIAN/control
bash "$here/session.sh" "$PWD"
bash "$here/metadata.sh" "$PWD"
for script in preinst postinst postrm; do sh -n "DEBIAN/$script"; done
find . -path ./DEBIAN -prune -o -type f -print0 | LC_ALL=C sort -z | xargs -0r md5sum | sed 's|  \./|  |' > DEBIAN/md5sums
sed -i "s/^Installed-Size:.*/Installed-Size: $(du -sk --exclude=DEBIAN . | cut -f1)/" DEBIAN/control
dpkg-deb --root-owner-group -Zxz -z3 --build . "$work/final.deb"
mv "$work/final.deb" "$deb"
