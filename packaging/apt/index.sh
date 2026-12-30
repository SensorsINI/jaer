#!/usr/bin/env bash
# Run against a staging directory containing pool/main/jaer_*.deb.
set -euo pipefail
cd "$1"
suite=dists/stable
bin=$suite/main/binary-amd64
mkdir -p "$bin/by-hash/"{SHA256,SHA512}
for file in pool/main/*.deb; do
    [[ $(dpkg-deb -f "$file" Package) == jaer && $(dpkg-deb -f "$file" Architecture) == amd64 ]]
done
apt-ftparchive packages pool > "$bin/Packages"
gzip -n -c "$bin/Packages" > "$bin/Packages.gz"
for file in "$bin"/Packages{,.gz}; do
    cp "$file" "$bin/by-hash/SHA256/$(sha256sum "$file" | cut -d' ' -f1)"
    cp "$file" "$bin/by-hash/SHA512/$(sha512sum "$file" | cut -d' ' -f1)"
done
{
    echo "Valid-Until: $(LC_ALL=C date -u -Rd '+30 days')"
    apt-ftparchive -o APT::FTPArchive::Release::Origin=SensorsINI \
        -o APT::FTPArchive::Release::Label=jAER \
        -o APT::FTPArchive::Release::Suite=stable \
        -o APT::FTPArchive::Release::Codename=stable \
        -o APT::FTPArchive::Release::Architectures=amd64 \
        -o APT::FTPArchive::Release::Components=main \
        -o APT::FTPArchive::Release::Acquire-By-Hash=yes release "$suite"
} > "$suite.tmp"
mv "$suite.tmp" "$suite/Release"
