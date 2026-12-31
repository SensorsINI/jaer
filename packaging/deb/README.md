# jAER on Debian and Ubuntu

Use the amd64 .deb from [jAER releases](https://github.com/SensorsINI/jaer/releases). Install the downloaded file with Software Install or `sudo apt install ./<filename>.deb`. A plain .deb does not enroll in an update feed. When an enrolling release is available, use Ubuntu **Software Updater** or a targeted APT upgrade. See [the signed APT pilot](../apt/README.md) for the rollout gate.

## Updating a .deb installation

**Help → Check for updates**, the About dialog and scheduled checks compare the installed version with the latest stable release in `updates.xml`. New descriptors include Debian media 45. Older descriptors use Unix media 37 for the version only.

Choose **Update with APT** to refresh the package lists and check for an available jAER upgrade. A GitHub release may appear before its APT package. If no upgrade is available, jAER stays open. Save your work before **Quit and install**. The desktop helper waits for jAER to exit, asks PackageKit to install the trusted amd64 jAER update, then offers to launch jAER. The system handles authentication and any required dependencies. jAER never collects passwords.

For a terminal fallback, **Copy APT command** copies the following line. Paste it in a terminal, close jAER, then press Enter.

```sh
sudo apt update && sudo apt install --only-upgrade jaer
```

The first command refreshes the configured package lists. The second requests an upgrade of the installed `jaer` package. jAER never runs sudo or downloads the .sh for this installation. If the feed is disabled or APT cannot offer the release, use the linked Linux .deb.

## Switching from a .sh installation in 3.10.1

Quit the old copy and launch **jAER** using `/usr/bin/jaer`. A pin or bare `jaer` command can still open a previous install. The first graphical launch checks install4j identity and media, desktop entries, the command link and GNOME favorites. Choose **Migrate**, **Keep both** or **Decide later**. Use `jaer-migrate --gui` to revisit Keep both. Older .sh binaries cannot display this new offer themselves.

- Menu changes are per-user overrides in the XDG applications folder. GNOME pin replacement keeps the same position. Other desktops may require manual repinning. User preferences and recordings are never moved.
- Switching an old root-owned `/usr/local/bin/jaer` link affects all users and needs explicit administrator approval. It is parked as `jaer.before-deb` alongside the original. Unrelated files and existing backups are left alone. Open a new terminal or run `hash -r` in Bash, then check `type -a jaer`. Aliases and other PATH entries are not rewritten.
- Keep the previous installation until you verify the new one. The optional uninstall wizard is separate from rollback and unavailable when the old system link is detected. Never invoke an uninstaller against an overlapping Debian tree.
- **Before removing the Debian package**, run `jaer-migrate --rollback` for each migrated account. The migration record is in `$XDG_STATE_HOME/jaer/migration.json` (default `~/.local/state/jaer/`). Later edits are preserved and reported. The package manager never edits home directories or restores administrator links.

Run as an ordinary user. Choose one apply mode.

```sh
jaer-migrate --dry-run
jaer-migrate --apply                  # menu and GNOME favorite only
jaer-migrate --apply --system-link    # also ask for administrator approval
jaer-migrate --rollback
```

## Build and test

Linux `ant release-linux` and `ant install4j-linux` run `prepare.sh` on install4j Debian media 45 before optional APT enrollment. For a raw install4j export run `bash packaging/deb/prepare.sh path/to/installer.deb` once on Linux before generating checksums. Do not redistribute modified historical release assets. The executable, migration tool, root helper and marker are dpkg-owned. The postinstall script creates the desktop entry. No GUI runs from dpkg. The pre-install check refuses a conflicting /opt/jAER tree and unmanaged command files. Review and back up any conflict before moving it aside.

```sh
python3 -B packaging/deb/test_migration.py
JAER_TEST_GTK=1 xvfb-run -a /usr/bin/python3 -B packaging/deb/test_migration.py
```

For the optional lab fixture, set `JAER_TEST_DEB_ROOT` to the extracted prepared 3.10.0 test package. It reads the existing 3.9.0 installation, a GNOME favorite and system link, then tests on copies in a temporary tree. For release acceptance use an Ubuntu VM with both installs, verify one menu entry, CLI resolution, pins and rollback with and without authorization, then test an upgrade and purge.
