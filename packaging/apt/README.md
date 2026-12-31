# jAER APT pilot

Run on Linux as an ordinary user with apt-utils, dpkg, GnuPG and gzip.

```bash
bash packaging/apt/test-signing.sh --install-test
bash packaging/apt/test-signing.sh --check-deb /path/to/installer.deb
```

The first command builds two small jaer fixtures, a file-based repository and an isolated dpkg database. It tests APT's upgrade decision and download, then uses dpkg with a temporary root for lifecycle tests. Only synthetic packages with DPKG_ROOT-aware scripts may run in this mode. The second command finalizes a copy of a real installer and validates the contents without running its scripts. Both generate disposable keys outside the checkout and discard the output. Never publish pilot packages.

## Release gate

Enrollment is off by default. Stable tags can opt in through the release workflow only after the repository is live. RC, snapshot and ordinary manual builds stay unchanged. This directory contains the public archive keyring. Compare it with `public/jaer-archive-keyring.gpg` in the publisher checkout and verify the primary fingerprint against the offline record. After signed feed acceptance, set JAER_APT_PRIMARY_FINGERPRINT to the reviewed 40-character uppercase primary fingerprint, then set JAER_APT_ENABLED to true in repository Actions variables. Do not put signing credentials in the application repository.

When enrollment is enabled, the package ships a keyring and source template. On first configuration it installs /etc/apt/sources.list.d/jaer.sources unless that file already exists. It tracks ownership under /var/lib/jaer-apt, preserves edits and deletions during upgrades, saves its source on removal and discards saved settings on purge. Set Enabled: no in the source to opt out. APT will use the repository on the next refresh. It cannot authenticate the initial local installer.

## Staging

Place validated packages under a fresh staging directory in pool/main/. Run index.sh with the staging directory, then sign.sh with the public keyring and the staging directory's dists/stable path. Use bash. Signing requires an isolated GNUPGHOME, SIGNER set to the full signing subkey fingerprint and APT_SIGNING_PASSPHRASE. Both signatures are checked with gpgv. The Release expires in 30 days.

These scripts do not deploy. A separate publisher must validate release provenance, retain previous package and by-hash URLs, renew metadata and verify HTTPS before the gate opens.
