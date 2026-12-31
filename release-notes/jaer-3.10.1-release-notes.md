**jAER 3.10.1** brings system-managed updates to **Debian and Ubuntu**. Install the new `.deb` once to get future releases through jAER’s signed APT repository. In GNOME Software, you can now find jAER by name, open it and uninstall it.

If you used the old `.sh` installer, the new package can [switch your GNOME dock shortcut and `jaer` command](#linux-migration). **Fedora** users can try the new `.rpm` with manual updates. See [3.10.0](https://github.com/SensorsINI/jaer/releases/tag/3.10.0) for the previous release.

## Download

| You have | CPU | Download | Signing / verification |
|---|---|---|---|
| **Windows** 10 / 11 | x64 | [jAER_windows-x64_3_10_1.exe](https://github.com/SensorsINI/jaer/releases/download/3.10.1/jAER_windows-x64_3_10_1.exe) | Microsoft Azure Artifact Signing (Authenticode) |
| **macOS** | Apple Silicon | [jAER_macos_aarch64_3_10_1.dmg](https://github.com/SensorsINI/jaer/releases/download/3.10.1/jAER_macos_aarch64_3_10_1.dmg) | Apple Developer ID, notarized |
| **macOS** | Intel | [jAER_macos_3_10_1.dmg](https://github.com/SensorsINI/jaer/releases/download/3.10.1/jAER_macos_3_10_1.dmg) | Apple Developer ID, notarized |
| **Debian** / **Ubuntu** | amd64 | [jAER_linux-amd64_3_10_1.deb](https://github.com/SensorsINI/jaer/releases/download/3.10.1/jAER_linux-amd64_3_10_1.deb) | HTTPS download · SHA-256<br>`{{JAER_DEB_SHA256}}` |
| **Fedora** (testing) | x86_64 | [jaer-3.10.1-1.x86_64.rpm](https://github.com/SensorsINI/jaer/releases/download/3.10.1/jaer-3.10.1-1.x86_64.rpm) | Unsigned standalone RPM · manual updates |
| Any OS | Sample data (~995 MB) | [jaer-sample-data.zip](https://github.com/SensorsINI/jaer/releases/download/3.10.1/jaer-sample-data.zip) ([README](https://github.com/SensorsINI/jaer/blob/master/jaerSampleData/README.md)) | |

Each installer includes [Eclipse Temurin](https://adoptium.net/) JDK 25. You do not need to install Java separately. See the **[Install Guide](https://jaerproject.org/install/)** for setup and removal.

On **Windows**, use `winget install SensorsINI.jAER`. On **macOS**, use `brew install --cask jaer` from the `sensorsini/jaer` tap. Both catalogs update after release.

On **Fedora Workstation**, download the RPM and run `sudo dnf install ./jaer-3.10.1-1.x86_64.rpm` from the download folder. Repeat with each new RPM. This test package adds no repository. The standalone Linux `.sh` installer has been retired.

### Manage jAER in GNOME Software on Ubuntu

<img src="https://raw.githubusercontent.com/SensorsINI/jaer/master/release-notes/3.10.1/jaer-ubuntu-gnome-software-info.png" alt="Ubuntu Software showing the jAER icon, DAVIS hotel bar recording, application description and LGPL license" width="642" />

After installation, search for **jAER** in Software to open or remove it. When you first open the downloaded `.deb`, Software may show a generic icon and “Unknown License”. The installed listing includes the jAER icon, a screenshot of a sample recording and the LGPL license.

On **Debian** and **Ubuntu**, install the **3.10.1 stable .deb** once, even if you already have an older `.deb`. The installer automatically adds [jAER](https://apt.jaerproject.org/) to your system’s software sources so you can get future versions through APT without downloading another installer.

jAER checks for updates automatically. You can also choose **Help → Check for updates**. Choose **Update with APT** to check the available package. Save your work before **Quit and install**. Your desktop may ask for administrator approval. When the update finishes, choose **Launch jAER**. **Copy APT command** remains available for terminal users.

See the [Linux guide](https://jaerproject.org/install/#linux) for APT verification and opt-out. The initial download uses HTTPS. APT checks signed metadata for future updates. Only stable Debian builds enroll.

### Factory presets and personal settings

The first time you load bias settings or import filter preferences, jAER opens the read-only factory presets. To keep your changes, choose **Save personal copy** in the bias window or **Export preferences** in the filter window. Each window remembers its own folder.

| Bias settings | Filter preferences |
|---|---|
| <img src="https://raw.githubusercontent.com/SensorsINI/jaer/master/release-notes/3.10.1/hardware-settings-locations.png" alt="Bias File menu with Save personal copy, Factory bias settings and My bias settings" width="291" /> | <img src="https://raw.githubusercontent.com/SensorsINI/jaer/master/release-notes/3.10.1/filter-settings-location.png" alt="Filter File menu with Import and Export preferences, Factory filter settings and My filter settings" width="253" /> |
| Personal copies go in `jAER/deviceSettings` under your home folder. | Exports go in `jAER/filterSettings` under your home folder. |

Use **File → Factory bias settings** or **File → My bias settings** to switch folders. The filter window has the same shortcuts for filters. New recordings default to `jAER/recordings` under your home folder. Back up any personal files in an older installation before removing it.

<h3 id="linux-migration">Switch from the Linux .sh installer to the .deb</h3>

Quit jAER before installing the `.deb`. On Ubuntu, the installer now switches your old jAER menu entry and GNOME dock pin to the Debian version. If a shortcut still launches the old copy, start `/usr/bin/jaer` once. If the terminal command still opens the old version, run `jaer-migrate --gui` and choose **Switch terminal command**. This requires administrator approval. Your recordings and preferences stay in place. Run `jaer-migrate --rollback` before removing the Debian package to restore the old shortcuts.

## Also in this release

The [software comparison](https://github.com/SensorsINI/jaer/blob/master/docs/event-sensor-software-comparison-table.md) updates the synchronized recording and Python support rows. [jaerproject.org](https://jaerproject.org/) now counts stable download clicks with Google Analytics. For maintainers, [new Ant targets](https://github.com/SensorsINI/jaer/blob/master/docs/README-releasing-tagging.md#package-managers) prepare WinGet and Homebrew updates from the published installers.

<h3 id="slow-lz4">Remember my choice for slow AEDAT-4 files</h3>

Some DV recordings use dependent-block LZ4 compression, which slows down playback in jAER. When you open one, **Yes** makes an optimized copy next to the original. **No** opens the original. Choose **Always** or **Never** to remember your answer for future files.

<img src="https://raw.githubusercontent.com/SensorsINI/jaer/master/release-notes/3.10.1/convert-aedat4-ask-dialog.png" alt="The Slow LZ4 dialog offers Yes, No, Always, Never and Cancel." width="600" />

To change your mind, open **File → Preferences → Convert slow LZ4 files** and choose **Ask**, **Always convert** or **Never convert**. ([bb3f9f148](https://github.com/SensorsINI/jaer/commit/bb3f9f148))

<img src="https://raw.githubusercontent.com/SensorsINI/jaer/master/release-notes/3.10.1/convert-aedat4-ask-prefs.png" alt="File preferences with Ask selected for slow LZ4 files." width="580" />

<h3 id="pyjaer">Control shared memory for one Python session</h3>

Reading events or frames in **pyjaer** now enables DNN shared memory for that session without changing your saved jAER preferences. Call `jaer.close()` to restore the previous settings. The remote command `sharedmemory status` reports the active output mode, DAVIS frame output and connected clients. ([ecef49ae3](https://github.com/SensorsINI/jaer/commit/ecef49ae3))

Python users can install the matching client with `uv pip install pyjaer==3.10.1` once it is available on [PyPI](https://pypi.org/project/pyjaer/).

### Fixes

- If you restart jAER with remote control enabled, a running [pyjaer](https://github.com/SensorsINI/jaer/blob/master/pyjaer/README.md) plot can reconnect and resume reading events or frames.
- Closing a Matplotlib window stops the live plot example and restores the shared-memory settings. While playback is idle, waiting for a frame no longer opens a new TCP connection on every poll. ([ecef49ae3](https://github.com/SensorsINI/jaer/commit/ecef49ae3))
- The remote-control log groups repeated commands of the same type for 15 seconds and reports how many it skipped logging. ([6aabf34cb](https://github.com/SensorsINI/jaer/commit/6aabf34cb))
