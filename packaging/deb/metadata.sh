#!/bin/bash
# Apply to the unpacked Debian tree before computing file checksums.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
cd "${1:?Expected an unpacked jAER package directory}"
grep -qx 'Package: jaer' DEBIAN/control
# PackageKit 1.2.8's APT backend always returns "unknown" for the license.
# Include it in the visible description as well as the machine-readable fields.
# The first Description line is the summary. Continuations are the body.
awk '
    /^[^ \t]/ { skip = ($0 ~ /^(Description|License|Homepage):/) }
    !skip && NF { print }
' DEBIAN/control > DEBIAN/control.new
cat >> DEBIAN/control.new <<'EOF'
Homepage: https://jaerproject.org/
License: LGPL-2.1-or-later
Description: jAER - Record and replay data from event cameras and silicon cochleas
 View live sensor data, record events and play back recordings in slow motion.
 Apply filters to reduce noise, track objects and analyze events over time.
 .
 You can explore recordings without a camera. A Java runtime is included.
 Grab sample data from Help → Sample data in jAER.
 .
 jAER is free and open source under the GNU LGPL version 2.1 or later.
EOF
mv DEBIAN/control.new DEBIAN/control
install -Dm644 "$here/../../COPYING" usr/share/doc/jaer/copyright
install -Dm644 "$here/org.jaerproject.jaer.metainfo.xml" usr/share/metainfo/org.jaerproject.jaer.metainfo.xml
