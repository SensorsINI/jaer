# Personal settings and recordings

## Load a preset and keep your changes

1. In Hardware Configuration, choose **File → Load settings…**. In the Filters window, choose **File → Import preferences…**. The first chooser opens among the supplied presets. Hardware Configuration starts in the camera family folder when available.
2. Adjust the settings. Choose **Save settings as…** or **Export preferences…**. jAER suggests your personal folder. Choose a name and save. For NRV cameras, the text file stores the live registers. Saving leaves the camera running with its current settings.
3. Next time you load settings, the chooser returns to your last file for that window and camera. Under **File → Recent files/folders**, use **Factory bias settings (read-only)…** or **My bias settings…** to switch locations. The Filters window has the corresponding filter shortcuts. Opening a folder and cancelling leaves the last file unchanged.
4. To restore a preset, choose the factory shortcut and load the supplied file. Your saved copies remain available. Loading an NRV preset can change the live camera registers. Check the confirmation before continuing.

Saving from a factory preset opens a chooser. Subsequent **Save** operations can update your personal copy. Java Preferences still hold the live configuration. Editing an XML file on disk takes effect when you import it.

## Where files go

The home directory is normally `/home/<user>` on Linux, `C:\Users\<user>` on Windows and `/Users/<user>` on macOS. The table uses `~` for that directory.

| Content | Default location |
| --- | --- |
| Bias XML and NRV scripts | `~/jAER/deviceSettings/` with camera subfolders |
| Filter chain and individual filter exports | `~/jAER/filterSettings/` |
| New recordings and generated data | `~/jAER/recordings/` |
| Sample downloads | `~/jaerSampleData/` |
| Optional TensorFlow native downloads | `~/.jaer/lib/` |
| Session logs, file indexes, marks and temporary files | `jaer/` under the OS temporary directory |

jAER creates personal directories as needed. If an older installer or a source checkout occupies `~/jAER`, jAER uses `~/jAER-Data` instead. It keeps using that directory after the old installation is removed. Back up your personal files separately. Upgrades can replace the supplied presets. Files edited inside an old installation must be copied out before removing it.

A reachable, writable recording folder selected by the user takes precedence. The old temporary default gives way to the personal folder. If the personal recording folder cannot be created, jAER logs a warning and falls back to temporary storage. Check the destination in the recording dialog before recording. A writable custom sample destination is also remembered. Existing samples in the application remain readable.

## Write audit and maintenance

- [JaerUserFiles](../src/net/sf/jaer/util/JaerUserFiles.java) resolves factory resources from the running code location and handles personal directories. XML and NRV saves check the destination, finish writing a sibling temporary file and then replace the target. A failed serialization preserves the previous file.
- [SettingsFileDialog](../src/net/sf/jaer/util/SettingsFileDialog.java) and [RecentFiles](../src/net/sf/jaer/util/RecentFiles.java) build the folder shortcuts for each window. Separate histories under `/jaer/recentSettings` prevent a bias file from appearing as a filter chain. The original mixed history is left untouched. Single-filter exports add their folder to the menu so they cannot be mistaken for full-chain imports.
- The viewer, VCR, DataLogger and motion flow use personal recording defaults. The audit also covered relative output names in trackers, calibration and frame tools, cochlea filters, slot cars, servo and fishing projects, video and text writers, and experimental debug logs. Generated filter state and rod sequences use personal filter settings. Pretrained networks, firmware and other bundled inputs remain readable from the installation.
- The sample helper leaves installed legacy sample folders in place. TensorFlow downloads no longer probe or write the application library directory. Java diagnostics fall back to `~/.jaer/tmp` when the normal temporary folder is unavailable. Native JVM crash and replay paths are selected by launcher flags before Java starts. The Java fallback cannot redirect those flags.
- Explicit user and command-line destinations, sidecars next to a chosen output, developer Git updates and standalone demos have their own path rules. A read-only destination can still fail for those operations. The settings protection is scoped to application-managed saves.

## Acceptance checks

Run [JaerUserFilesTest](../test/net/sf/jaer/util/JaerUserFilesTest.java) with the recording, sample folder, bias and NRV tests. For each packaged platform, repeat the steps above with fresh preferences and a standard user account. Verify the factory files are unchanged and personal files reopen after an upgrade. Check a real NRV save and reload, a short recording, a sample download and the session log. On a shared Linux desktop, repeat under a second login.
