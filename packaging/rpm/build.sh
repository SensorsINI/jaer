#!/usr/bin/env bash
# Reuse the application and Temurin runtime from the Linux build. No Debian
# maintainer scripts, systemd services, launcher wrappers or APT configuration.
set -euo pipefail
[[ $# == 1 ]]
deb=$(realpath "$1")
version=$(dpkg-deb -f "$deb" Version)
[[ $version =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]
[[ $(dpkg-deb -f "$deb" Architecture) == amd64 && $(dpkg-deb -f "$deb" Package) == jaer ]]
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
dpkg-deb -x "$deb" "$work/input"
cd "$work"
app=input/opt/jAER
[[ -x $app/jaer && -x $app/jre/bin/java && -f $app/dist/jAER.jar ]]
printf 'rpm\n' > "$app/.jaer-packaged-install"
cat > jaer.spec <<'SPEC'
%global __os_install_post %{nil}
%global _build_id_links none
Name: jaer
Version: %{jaer_version}
Release: 1
Summary: Record and replay event camera and silicon cochlea data
License: LGPL-2.1-or-later
URL: https://jaerproject.org/
ExclusiveArch: x86_64
AutoReqProv: no
Requires: libusb1, libX11, libXext, libXi, libXrender, libXtst, fontconfig, libglvnd-glx, alsa-lib

%description
jAER event sensor desktop application with a bundled Java runtime.
Install newer RPMs manually with DNF.

%install
mkdir -p %{buildroot}/opt %{buildroot}/usr/bin %{buildroot}/usr/share/applications
cp -a %{_topdir}/input/opt/jAER %{buildroot}/opt/
ln -s /opt/jAER/jaer %{buildroot}/usr/bin/jaer
cat > %{buildroot}/usr/share/applications/jaer.desktop <<'DESKTOP'
[Desktop Entry]
Type=Application
Name=jAER
Comment=Desktop application for neuromorphic event cameras
Exec=/opt/jAER/jaer %%U
Icon=/opt/jAER/SplashScreen.png
Terminal=false
Categories=Science;
DESKTOP
install -Dm644 %{_topdir}/input/usr/share/metainfo/org.jaerproject.jaer.metainfo.xml %{buildroot}/usr/share/metainfo/org.jaerproject.jaer.metainfo.xml

%files
%defattr(-,root,root,-)
/opt/jAER
/usr/bin/jaer
/usr/share/applications/jaer.desktop
/usr/share/metainfo/org.jaerproject.jaer.metainfo.xml
SPEC
rpmbuild -bb --define "_tmppath $work" --define "_topdir $work" --define "jaer_version $version" --define '_binary_payload w5.zstdio' jaer.spec
rpmfile="RPMS/x86_64/jaer-$version-1.x86_64.rpm"
rpm -K "$rpmfile"
rpm -qpl "$rpmfile" > list
grep -qx /opt/jAER/dist/jAER.jar list
grep -qx /usr/bin/jaer list
if grep -E '^/(etc/apt|usr/(share/(keyrings|jaer-apt)|lib/jaer))' list; then exit 1; fi
mv "$rpmfile" "$(dirname "$deb")/jaer-$version-1.x86_64.rpm"
