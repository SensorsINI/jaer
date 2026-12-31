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

Quit the old copy before installing the `.deb`. On Ubuntu with GNOME, installation asks the desktop session to switch verified install4j menu entries and dock pins to the packaged jAER. No choice of versions is required. A user service retries at graphical login and the packaged launcher checks again on startup. If a pin still opens the old copy, launch `/usr/bin/jaer` once. Other desktops may require manual repinning.

An old `/usr/local/bin/jaer` shortcut takes precedence over the packaged command. Run `jaer-migrate --gui` and select **Switch terminal command** to authorize the change for all users. This parks only the verified root-owned link as `jaer.before-deb`. Open a new terminal or run `hash -r` in Bash. Verify with `type -a jaer`. Aliases and unrelated commands are left alone.

The helper runs as your desktop user. It hides old menu entries, preserves the pin position and leaves recordings, preferences and the previous installation on disk. It respects an earlier explicit decision to keep both versions or roll back. Run `jaer-migrate --apply` to switch again.

**Before removing the Debian package**, run `jaer-migrate --rollback` as each migrated user. The saved state lives in `$XDG_STATE_HOME/jaer/migration.json` (normally under `~/.local/state`). Later manual edits are preserved and reported. Keep the previous files until you are finished testing rollback.

```sh
jaer-migrate --dry-run
jaer-migrate --apply                  # menu and GNOME favorite
jaer-migrate --apply --system-link    # also authorize the terminal command
jaer-migrate --rollback
```

## Build and test

Linux `ant release-linux` and `ant install4j-linux` run `prepare.sh` on install4j Debian media 45 before optional APT enrollment. For a raw install4j export run `bash packaging/deb/prepare.sh path/to/installer.deb` once on Linux before generating checksums. Do not redistribute modified historical release assets. The executable, migration tool, root helper and marker are dpkg-owned. The postinstall script creates the desktop entry. No GUI runs from dpkg. The pre-install check refuses a conflicting /opt/jAER tree and unmanaged command files. Review and back up any conflict before moving it aside.

```sh
python3 -B packaging/deb/test_metadata.py
python3 -B packaging/deb/test_migration.py
JAER_TEST_GTK=1 xvfb-run -a /usr/bin/python3 -B packaging/deb/test_migration.py
```

For the optional lab fixture, set `JAER_TEST_DEB_ROOT` to the extracted prepared 3.10.0 test package. It reads the existing 3.9.0 installation, a GNOME favorite and system link, then tests on copies in a temporary tree. For release acceptance use an Ubuntu VM with both installs, verify one menu entry, CLI resolution, pins and rollback with and without authorization, then test an upgrade and purge.
