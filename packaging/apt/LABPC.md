# Try a real jAER upgrade on labpc, 3.9.0 → 3.10.0

Finish and clean up the same day. The temporary signing key expires after 24 hours. The helper downloads about 435 MB from the official [3.9.0](https://github.com/SensorsINI/jaer/releases/tag/3.9.0) and [3.10.0](https://github.com/SensorsINI/jaer/releases/tag/3.10.0) releases, verifies their SHA-256 hashes and adds local APT enrollment to both packages. The application builds keep their original versions. Use the system updater for this trial. Neither release contains the new Help → Check for Updates code.

### 1. Prepare the trial

Run as tobi in a terminal on labpc.

```bash
cd ~/Dropbox/GitHub/SensorsINI/jaer
bash packaging/apt/desktop-pilot.sh
```

Wait for **Candidate: 3.10.0** and the final **Open this folder in Files** line. Copy the printed /var/tmp/jaer-trial.… path. The helper simulated an installed 3.9.0 in a private APT database. Nothing is installed yet. To stop here, delete just that folder in Files.

### 2. Install and launch

**This changes system packages and adds a temporary local APT source.** In Files press Ctrl+L, paste the trial folder path and open **Start-here-3.9.0.deb** in Software Install or GDebi. Confirm 3.9.0 and install. Leave the trial folder in place.

Quit any old jAER instance. Launch `/opt/jAER/jaer`, check Help → About for **3.9.0**, then quit. A pinned launcher and the `jaer` command may still point to an older .sh installation. Keep those links intact.

### 3. Try the update

On Ubuntu 24.04, open **Software Updater** (`update-manager`). The **Software** app can install a local .deb but its Updates tab omitted APT upgrades on the lab PC. **Software & Updates** manages repositories and preferences.

1. Expand **Details of updates**. Right-click an update and choose **Deselect All**.
2. Under **Other updates**, look for **Desktop Java application for event cameras and silicon cochleas** (198.3 MB in this trial). Verify the package is `jaer`. Select only its checkbox.
3. Click **Install Now** only if no other changes are selected. Leave firmware, drivers and unrelated packages alone. Defer any restart requested for earlier updates.

If Software Updater is missing or the package is absent, refresh APT and inspect the candidate.

```bash
sudo apt update
apt policy jaer
```

With **3.9.0** installed and **3.10.0** offered by this trial's file repository, reopen Software Updater. If a graphical upgrade is unavailable, record that separately and use `sudo apt install --only-upgrade jaer`. Stop if it proposes unrelated changes.

Confirm `dpkg-query -W jaer` reports **3.10.0**. Run `gtk-launch jaer.desktop` or `/opt/jAER/jaer` and verify Help → About. Expect no install4j wizard.

### 4. Clean up, even if the upgrade fails

Quit jAER, then run these commands while the trial folder still exists.

```bash
sudo apt purge jaer
test ! -e /etc/apt/sources.list.d/jaer.sources && echo "Trial source removed"
sudo apt update
```

Once the source is gone, delete only the printed trial folder in Files. If a step fails, keep the terminal output for troubleshooting.
