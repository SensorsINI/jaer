#!/usr/bin/env bash
set -euo pipefail
[[ $# == 4 ]]
version=$1 primary=$2 key=$3 deb=$4
[[ $version =~ ^[0-9]+\.[0-9]+\.[0-9]+$ && $primary =~ ^[A-F0-9]{40}$ ]]
[[ $(dpkg-deb -f "$deb" Version) == "$version" ]]
actual=$(gpg --batch --with-colons --show-keys "$key" | awk -F: '$1=="pub"{p=1} $1=="fpr" && p{print $10; p=0}')
[[ $actual == "$primary" ]]
here=$(cd "$(dirname "$0")" && pwd)
bash "$here/enroll.sh" "$deb" "$key" "$deb.new"
mv "$deb.new" "$deb"
sha256sum "$deb"
