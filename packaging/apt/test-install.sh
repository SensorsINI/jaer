#!/usr/bin/env bash
# Only use synthetic, DPKG_ROOT-aware scripts with --force-script-chrootless.
set -euo pipefail
[[ $EUID != 0 ]]
here=$(cd "$(dirname "$0")" && pwd)
key=$(realpath "$1")
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
cd "$work"
umask 022
export LC_ALL=C
root=$work/root
mkdir -p fixture/DEBIAN repo/pool/main "$root/var/lib/dpkg" lists/partial cache/archives/partial empty
touch "$root/var/lib/dpkg/status"
for script in postinst postrm; do
    printf '#!/bin/sh\nexit 0\n' > fixture/DEBIAN/$script
    chmod 755 fixture/DEBIAN/$script
done
for v in 1 2; do
    printf 'Package: jaer\nVersion: %s\nArchitecture: amd64\nMaintainer: Test <test@example.invalid>\nDescription: disposable fixture\n' "$v" > fixture/DEBIAN/control
    dpkg-deb --build fixture base.deb
    bash "$here/enroll.sh" base.deb "$key" "repo/pool/main/jaer_${v}_amd64.deb"
done
bash "$here/index.sh" repo
bash "$here/sign.sh" "$key" repo/dists/stable
pkg() {
    dpkg --root="$root" --log="$work/dpkg.log" --force-not-root --force-script-chrootless "$@"
}
pkg -i repo/pool/main/jaer_1_amd64.deb
src=$root/etc/apt/sources.list.d/jaer.sources
cmp "$src" "$here/jaer.sources"
cmp "$root/usr/share/keyrings/jaer-archive-keyring.gpg" "$key"
sed -e "s|https://apt.jaerproject.org|file:$work/repo|" -e "s|Signed-By: /|Signed-By: $root/|" "$src" > test.sources
export APT_CONFIG=$work/apt.conf
cat > apt.conf <<EOF
Dir::Etc::parts "$work/empty";
Dir::Etc::main "/dev/null";
Dir::Etc::sourcelist "$work/test.sources";
Dir::Etc::sourceparts "$work/empty";
Dir::State "$work";
Dir::State::status "$root/var/lib/dpkg/status";
Dir::Cache "$work/cache";
Dir::Log "$work";
Acquire::Languages "none";
EOF
apt-get --error-on=any update
apt-cache policy jaer
apt-get -s upgrade | grep '^Inst jaer .*2 '
apt-get download jaer
cmp jaer_2_amd64.deb repo/pool/main/jaer_2_amd64.deb
echo 'Enabled: no' >> "$src"
pkg -i jaer_2_amd64.deb
grep -qx 'Enabled: no' "$src"
pkg -r jaer
[[ ! -e "$src" ]]
pkg -i jaer_2_amd64.deb
grep -qx 'Enabled: no' "$src"
rm "$src"
pkg -i jaer_2_amd64.deb
[[ ! -e "$src" ]]
pkg -P jaer
[[ ! -e "$root/var/lib/jaer-apt" ]]
pkg -i jaer_2_amd64.deb
cmp "$src" "$here/jaer.sources"
pkg -P jaer
[[ ! -e "$src" ]]
mkdir -p "$(dirname "$src")"
echo '# managed by administrator' > "$src"
pkg -i jaer_2_amd64.deb
pkg -P jaer
grep -qx '# managed by administrator' "$src"
mkdir -p fresh/partial
if apt-get -o Dir::State::lists="$work/fresh" --error-on=any update > missing.log 2>&1; then exit 1; fi
grep 'NO_PUBKEY' missing.log
# Restore the test key so the next failure proves a bad signature.
install -Dm644 "$key" "$root/usr/share/keyrings/jaer-archive-keyring.gpg"
sed -i 's/^Label: jAER/Label: changed/' repo/dists/stable/InRelease
grep '^Label: changed' repo/dists/stable/InRelease
if apt-get -o Dir::State::lists="$work/fresh" --error-on=any update > rejection.log 2>&1; then exit 1; fi
cat rejection.log
grep -Ei 'BADSIG|invalid signature|invalid.*signature' rejection.log
echo 'APT pilot passed'
