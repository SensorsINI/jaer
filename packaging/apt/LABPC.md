# Labpc • Try the graphical jAER upgrade

**No production key or passphrase needed.** Use a normal Ubuntu desktop session. Finish and purge the trial the same day. The temporary signing key expires in 24 hours.

### 1. Prepare

```bash
cd ~/Dropbox/GitHub/SensorsINI/jaer
bash packaging/apt/desktop-pilot.sh
```

Allow several minutes and about 4 GB of free space. Wait for **Candidate: 3.10.0** and the final **Open this folder in Files** line. Nothing is installed yet. The private APT test simulates an installed 3.9.0.

The script verifies both downloads and gives the [3.9.0 release](https://github.com/SensorsINI/jaer/releases/tag/3.9.0) the new updater classes and desktop helper. This lets a real older application offer an upgrade to the [3.10.0 snapshot from cd6964768](https://github.com/SensorsINI/jaer/actions/runs/52901256163). Both packages use a signed local file repository. The target keeps the snapshot's application and helper unchanged. Never publish these test packages.

The script uses the saved snapshot under `tmp/snapshot-cd6964768/` if available, otherwise GitHub. If the moving snapshot changes, download the **jaer-linux** artifact from the linked run, extract it and pass the path to its .deb as the script's argument. The regular 3.10.0 release has the same filename but different contents. Keep the checksum check enabled.

### 2. Install the starter

In Files press Ctrl+L, paste the printed folder path and open **Start-here-3.9.0-gui.deb** with GDebi or Software Install. Authenticate to install the package and its temporary source. Keep the folder in place.

Quit old jAER windows. Launch **`/opt/jAER/jaer`** directly. Verify **Help → About** shows 3.9.0. Avoid old .sh launchers and dock pins. Choose **Decide later** if offered migration.

### 3. Test the graphical upgrade

1. Choose **Help → Check for Updates** or use the automatic prompt. Click **Update with APT**.
2. Confirm the package offered is **3.10.0**. First try **Cancel** and check that jAER stays open. Click **Update with APT** again.
3. Save work and choose **Quit and install**. Expect jAER to close, then a desktop authorization prompt if needed. Use your Ubuntu credentials. Do not approve unrelated changes.
4. Choose **Launch jAER**, defer migration, then verify **Help → About** and `dpkg-query -W jaer` both show **3.10.0**. Try the camera. Expect no install4j wizard.

If the graphical action fails, capture the error before using any fallback. Run `sudo apt update` and `apt policy jaer`. The candidate should come from the printed trial folder. A newer stable release can change the notification text. Only the **3.10.0** trial candidate is expected. If desired, separately test `sudo apt install --only-upgrade jaer` after closing the app.

### 4. Clean up even if the upgrade fails

Quit jAER. If you migrated the launcher during this trial, run `/usr/bin/jaer-migrate --rollback` as your regular user **before purging**. Verify the old dock pin and menu entry are restored. If rollback reports a conflict, stop and resolve it while the helper is still installed.

If you installed the starter, run these commands before deleting the trial folder.

```bash
sudo apt purge jaer
test ! -e /etc/apt/sources.list.d/jaer.sources && echo "Trial source removed"
sudo apt update
```

Once the source is gone, delete only the printed trial folder in Files. Leave your old .sh installation and unrelated system packages alone.
