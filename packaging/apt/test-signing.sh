#!/usr/bin/env bash
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
work=$(mktemp -d)
export GNUPGHOME="$work/keys"
trap 'gpgconf --kill all || true; rm -rf "$work"' EXIT
umask 077
mkdir "$GNUPGHOME"
uid='jAER disposable pilot <pilot@example.invalid>'
export APT_SIGNING_PASSPHRASE=temporary-test-only
generate() {
    gpg --batch --pinentry-mode loopback --passphrase-fd 0 "$@" <<< "$APT_SIGNING_PASSPHRASE"
}
generate --quick-generate-key "$uid" rsa2048 cert 1d
primary=$(gpg --with-colons --list-keys | awk -F: '$1=="fpr"{print $10}')
generate --quick-add-key "$primary" rsa2048 sign 1d
SIGNER=$(gpg --with-colons --list-keys | awk -F: '$1=="fpr"{s=$10} END{print s}')
export SIGNER
gpg --export "$primary" > "$work/archive.gpg"
echo 'Suite: stable' > "$work/Release"
bash "$here/sign.sh" "$work/archive.gpg" "$work"
echo changed >> "$work/Release"
if gpgv --keyring "$work/archive.gpg" "$work/Release.gpg" "$work/Release"; then
    echo 'Accepted modified metadata' >&2
    exit 1
fi
echo 'Verified both signatures and rejected modified metadata.'
if [[ ${1-} == --install-test ]]; then
    bash "$here/test-install.sh" "$work/archive.gpg"
fi
if [[ ${1-} == --check-deb ]]; then
    cp "$2" "$work/test.deb"
    version=$(dpkg-deb -f "$work/test.deb" Version)
    bash "$here/finalize.sh" "$version" "$primary" "$work/archive.gpg" "$work/test.deb"
    dpkg-deb -R "$work/test.deb" "$work/unpacked"
    cd "$work/unpacked"
    cmp usr/share/jaer-apt/jaer.sources "$here/jaer.sources"
    cmp usr/share/keyrings/jaer-archive-keyring.gpg "$work/archive.gpg"
    md5sum --quiet -c DEBIAN/md5sums
    echo 'Verified repackaged installer without executing its scripts.'
fi
