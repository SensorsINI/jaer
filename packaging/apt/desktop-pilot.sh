#!/usr/bin/env bash
# Prepare a local-only, same-day GUI trial. Never run as root.
set -euo pipefail
[[ $EUID != 0 ]]
here=$(cd "$(dirname "$0")" && pwd)
if dpkg-query -W jaer &>/dev/null || [[ -e /opt/jAER || -e /etc/apt/sources.list.d/jaer.sources || -e /var/lib/jaer-apt || -e /usr/share/keyrings/jaer-archive-keyring.gpg ]]; then
    echo 'Existing jAER installation or APT configuration found. Stop here.' >&2
    exit 1
fi
work=$(mktemp -d)
export GNUPGHOME=$work/keys
cleanup() {
    gpgconf --kill all || true
    rm -rf "$work"
    if [[ -n ${trial:-} && ! -f "$trial/READY" ]]; then
        rm -rf "$trial"
    fi
}
trial=
trap cleanup EXIT
umask 022
mkdir -m700 "$GNUPGHOME"
cd "$work"
# SHA-256 digests from the official GitHub release asset metadata.
download() {
    local version=$1 digest=$2 file="jAER_linux-amd64_${1//./_}.deb"
    echo "Downloading jAER $version"
    curl --proto '=https' -fsSL --retry 3 --max-filesize 300000000 \
        "https://github.com/SensorsINI/jaer/releases/download/$version/$file" -o "$version.deb"
    printf '%s  %s.deb\n' "$digest" "$version" | sha256sum --check -
    [[ $(dpkg-deb -f "$version.deb" Version) == "$version" ]]
}
download 3.9.0 9b51f53e4540a1f1358a42663c002e82a6b0073328adc32da30ab87290c3fcc0
download 3.10.0 778bd526c669b9450b028f54a42a518a90f0ddba755d6850db170cc8208d3835
trial=$(mktemp -d /var/tmp/jaer-trial.XXXXXXXX)
gpg --batch --passphrase '' --quick-gen-key 'Local jAER trial <pilot@example.invalid>' rsa2048 sign 1d
SIGNER=$(gpg --with-colons --list-keys | awk -F: '$1=="fpr"{print $10}')
export SIGNER
gpg --export "$SIGNER" > trial.gpg
cp "$here"/{enroll.sh,postinst.inc,postrm.inc} .
sed "s|https://apt.jaerproject.org|file:$trial/repo|" "$here/jaer.sources" > jaer.sources
mkdir -p "$trial/repo/pool/main"
start="$trial/Start-here-3.9.0.deb"
upgrade="$trial/repo/pool/main/jaer_3.10.0_amd64.deb"
bash enroll.sh 3.9.0.deb trial.gpg "$start"
bash enroll.sh 3.10.0.deb trial.gpg "$upgrade"
bash "$here/index.sh" "$trial/repo"
bash "$here/sign.sh" trial.gpg "$trial/repo/dists/stable"
# Check the real package upgrade candidate without registering a system source.
mkdir -p empty lists/partial cache/archives/partial
sed "s|Signed-By: .*|Signed-By: $work/trial.gpg|" jaer.sources > check.sources
dpkg-deb -f "$start" | sed '/^Package:/a Status: install ok installed' > status
export APT_CONFIG=$work/apt.conf
cat > apt.conf <<EOF
Dir::Etc::parts "$work/empty";
Dir::Etc::main "/dev/null";
Dir::Etc::sourcelist "$work/check.sources";
Dir::Etc::sourceparts "$work/empty";
Dir::State "$work";
Dir::State::status "$work/status";
Dir::Cache "$work/cache";
Dir::Log "$work";
Acquire::Languages "none";
EOF
apt-get --error-on=any update
LC_ALL=C apt-cache policy jaer | tee policy
grep -qx '  Installed: 3.9.0' policy
grep -qx '  Candidate: 3.10.0' policy
apt-get download jaer
cmp jaer_3.10.0_amd64.deb "$upgrade"
chmod 755 "$trial"
touch "$trial/READY"
echo "Open this folder in Files: $trial"
echo "Install Start-here-3.9.0.deb only. Purge jaer today before deleting this folder."
