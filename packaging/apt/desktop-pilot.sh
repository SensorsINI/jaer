#!/usr/bin/env bash
# Prepare a local-only, same-day GUI trial. Never run as root.
# Optional argument: a saved copy of the pinned snapshot .deb.
set -euo pipefail
verify=false
if [[ ${1-} == --verify-only ]]; then verify=true; shift; fi
[[ $EUID != 0 && $# -le 1 ]]
here=$(cd "$(dirname "$0")" && pwd)
snapshot="$here/../../tmp/snapshot-cd6964768/jAER_linux-amd64_3_10_0.deb"
[[ -f $snapshot ]] || snapshot=
if [[ $# == 1 ]]; then snapshot=$(realpath "$1"); fi
if ! "$verify" && { dpkg-query -W jaer &>/dev/null || [[ -e /etc/apt/sources.list.d/jaer.sources || -e /var/lib/jaer-apt || -e /usr/share/keyrings/jaer-archive-keyring.gpg ]]; }; then
    echo 'Existing jAER installation or APT configuration found. Stop here.' >&2
    exit 1
fi
if ! "$verify"; then
    # Older purges left a lone deb marker. Use the installer's conflict checks.
    DPKG_ROOT= sh "$here/../deb/preinst.sh" install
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
    local version=$1 digest=$2 tag=$3 saved=${4-} file="jAER_linux-amd64_${1//./_}.deb"
    if [[ -n $saved ]]; then
        cp "$saved" "$version.deb"
    else
        echo "Downloading jAER $tag"
        curl --proto '=https' -fsSL --retry 3 --max-filesize 300000000 \
            "https://github.com/SensorsINI/jaer/releases/download/$tag/$file" -o "$version.deb"
    fi
    printf '%s  %s.deb\n' "$digest" "$version" | sha256sum --check - || {
        echo "Unexpected $tag package. Do not install. Check the pinned build in LABPC.md." >&2
        exit 1
    }
    [[ $(dpkg-deb -f "$version.deb" Version) == "$version" ]]
    [[ $(dpkg-deb -f "$version.deb" Package) == jaer ]]
    [[ $(dpkg-deb -f "$version.deb" Architecture) == amd64 ]]
}
old="$HOME/.cache/jaer-updater-check/3.9.0.deb"
[[ -f $old ]] || old=
download 3.9.0 9b51f53e4540a1f1358a42663c002e82a6b0073328adc32da30ab87290c3fcc0 3.9.0 "$old"
# Snapshot workflow 52901256163, commit cd6964768. Same filename as stable.
download 3.10.0 499815f75f29b168f3943c04f79c6c12621b7b3e68bcf02bbcc579f8c0626df5 snapshot "$snapshot"

# Keep the real 3.9.0 version and payload, but backport the snapshot updater.
# The unmodified old application has no graphical Debian update action.
dpkg-deb -R 3.9.0.deb starter
dpkg-deb -R 3.10.0.deb target
test -x target/usr/lib/jaer/update
grep -q 'gir1.2-packagekitglib-1.0' target/DEBIAN/control
python3 "$here/pilot-updater.py" starter target
install -Dm755 target/usr/lib/jaer/update starter/usr/lib/jaer/update
install -m755 target/DEBIAN/preinst starter/DEBIAN/preinst
sed -i "s|^Depends: .*|Depends: $(dpkg-deb -f 3.10.0.deb Depends)|" starter/DEBIAN/control
# Intermediate file only. enroll.sh rebuilds the final package and checksums.
dpkg-deb --root-owner-group -Znone --build starter baseline.deb
trial=$(mktemp -d /var/tmp/jaer-trial.XXXXXXXX)
gpg --batch --passphrase '' --quick-gen-key 'Local jAER trial <pilot@example.invalid>' rsa2048 sign 1d
SIGNER=$(gpg --with-colons --list-keys | awk -F: '$1=="fpr"{print $10}')
export SIGNER
gpg --export "$SIGNER" > trial.gpg
cp "$here"/{enroll.sh,postinst.inc,postrm.inc} .
sed "s|https://apt.jaerproject.org|file:$trial/repo|" "$here/jaer.sources" > jaer.sources
mkdir -p "$trial/repo/pool/main"
start="$trial/Start-here-3.9.0-gui.deb"
upgrade="$trial/repo/pool/main/jaer_3.10.0_amd64.deb"
bash enroll.sh baseline.deb trial.gpg "$start"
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
if "$verify"; then
    echo 'Pilot packages and APT download verified. Discarding trial.'
    exit 0
fi
chmod 755 "$trial"
touch "$trial/READY"
echo "Open this folder in Files: $trial"
echo "Install Start-here-3.9.0-gui.deb only. Purge jaer today before deleting this folder."
