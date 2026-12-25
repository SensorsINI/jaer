# Homebrew cask (macOS)

The cask is [`Casks/jaer.rb`](Casks/jaer.rb). The tap users install from is [SensorsINI/homebrew-jaer](https://github.com/SensorsINI/homebrew-jaer) (`brew tap sensorsini/jaer`). That tap’s [README](https://github.com/SensorsINI/homebrew-jaer/blob/main/README.md) is the short user page. This folder is the copy in the jAER repo. Brew reads the tap, so each release updates both files.

A **cask** installs a finished GUI app from a DMG. jAER is a cask, so every command uses `--cask`. A **tap** is the GitHub repo Homebrew searches besides the official catalogs. Org `SensorsINI` and repo `homebrew-jaer` are the tap `sensorsini/jaer`.

```bash
brew tap sensorsini/jaer
brew trust --cask sensorsini/jaer/jaer   # once per machine, Homebrew 6+
brew install --cask jaer
brew upgrade --cask jaer
```

Homebrew 6 and later refuse the short name until that cask is trusted. The notarized DMG does not satisfy the check. `brew install --cask sensorsini/jaer/jaer` trusts only this cask.

GitHub Latest and `updates.xml` are a separate step. Run the list below only after that public tag is [Latest](https://github.com/SensorsINI/jaer/releases/latest). Tag pipeline: [`docs/README-releasing-tagging.md`](../../docs/README-releasing-tagging.md). The ant `install-macos-libusb` target only locates `libusb` on Apple Silicon.

## After each public release

The Ant targets hash the public-tag DMGs, write the cask, and open a draft tap PR. Hashing and the draft PR run on Windows. `brew audit` and `brew upgrade` still need a Mac.

```text
ant homebrew-cask
ant homebrew-pr
ant homebrew-update
```

`homebrew-cask` downloads both Latest DMGs, writes `packaging/homebrew/Casks/jaer.rb`, and does not commit. Dry run: `ant "-Dhomebrew.whatif=true" homebrew-cask`.

`homebrew-pr` copies that cask into a clone of [SensorsINI/homebrew-jaer](https://github.com/SensorsINI/homebrew-jaer) and opens one **draft** PR titled `Update jAER cask to <ver>`. Review that draft on GitHub, then mark it ready for review. The clone is `HOMEBREW_JAER`, then `-Dhomebrew.tap.dir=...`, then `%USERPROFILE%\homebrew-jaer` on Windows or `$HOME/homebrew-jaer` on a Mac. If that folder is missing, the target clones the tap there. Keep the clone outside Dropbox. Dry run: `ant "-Dhomebrew.whatif=true" homebrew-pr`.

`homebrew-update` is a convenience target: it runs `homebrew-cask`, then `homebrew-pr`. Use the two separate targets when you want to inspect the cask before the draft PR.

The numbered list below is the same process by hand. On a Mac, from the jAER repo, in one shell (the `ver` variable is reused below). Set `ver` to the public tag (`3.10.0`). The cask builds the DMG names from that string: `3.10.0` fetches `jAER_macos_aarch64_3_10_0.dmg` and `jAER_macos_3_10_0.dmg`. Hash those public-tag files. The public tag rebuilds the DMGs, so a hash from an `-rc` asset will not match Latest.

1. **Confirm the release** is public and both DMGs are notarized (`spctl` / stapler; [macos-notarization.md](../macos-notarization.md)).

   ```bash
   ver=3.10.0
   gh release view "$ver" -R SensorsINI/jaer --json tagName,isDraft,isPrerelease
   ```

   `isDraft` and `isPrerelease` are both false.

2. **Download both DMGs and hash them.** `on_arm` is the `aarch64` file. `on_intel` is `jAER_macos_<underscores>.dmg`.

   ```bash
   us=${ver//./_}
   dir="${TMPDIR:-/tmp}/jaer-$ver"
   mkdir -p "$dir"
   gh release download "$ver" -R SensorsINI/jaer -D "$dir" --clobber \
     -p "jAER_macos_aarch64_${us}.dmg" \
     -p "jAER_macos_${us}.dmg"
   shasum -a 256 \
     "$dir/jAER_macos_aarch64_${us}.dmg" \
     "$dir/jAER_macos_${us}.dmg"
   ```

3. **Confirm the installer app name** when install4j’s `installerName` may have changed. Expect `jAER 3.10.0 Installer.app` (media 38/39: `jAER ${compiler:sys.version} Installer`). This check needs a Mac. The cask already uses that name pattern.

   ```bash
   hdiutil attach "$dir/jAER_macos_aarch64_${us}.dmg"
   ls /Volumes/jAER*
   hdiutil detach "/Volumes/<name from ls>"
   ```

   An `-rc` DMG is enough for this name check. It is the wrong file for the SHA256 in step 2.

4. **Edit** [`Casks/jaer.rb`](Casks/jaer.rb):

   - `version "3.10.0"`
   - `sha256` inside `on_arm` (aarch64 DMG)
   - `sha256` inside `on_intel` (Intel DMG)
   - the comment that names the version and the installer `.app`

   The `url` lines already use `#{version}` and `version.tr(".", "_")`. Leave them. If step 3 showed a different `.app` name, change `installer_app` and the `xattr` path in `preflight_steps` to that name.

5. **Commit** `packaging/homebrew/Casks/jaer.rb` in the jAER repo.

6. **Open a draft tap PR** with the same file. Review the draft, then mark it ready for review. Merging that PR is what moves `brew install --cask jaer`.

   ```bash
   tap="${HOME}/homebrew-jaer"
   if [[ ! -d "$tap/.git" ]]; then
     git clone https://github.com/SensorsINI/homebrew-jaer.git "$tap"
   fi
   git -C "$tap" fetch origin
   git -C "$tap" switch main
   git -C "$tap" pull --ff-only origin main
   git -C "$tap" switch -c "jaer-$ver"
   cp packaging/homebrew/Casks/jaer.rb "$tap/Casks/jaer.rb"
   git -C "$tap" add Casks/jaer.rb
   git -C "$tap" commit -m "Update jAER cask to $ver"
   git -C "$tap" push -u origin HEAD
   gh pr create --draft --repo SensorsINI/homebrew-jaer --title "Update jAER cask to $ver" --body "Update the jAER cask to $ver from the public GitHub release DMGs."
   ```

7. **Check the tap** on a Mac after the draft is ready. `brew audit --cask --online` downloads both DMGs again and checks the SHA256 values.

   ```bash
   brew update
   brew audit --cask --online sensorsini/jaer/jaer
   brew livecheck --cask sensorsini/jaer/jaer
   HOMEBREW_NO_AUTO_UPDATE=1 brew upgrade --cask --yes sensorsini/jaer/jaer
   ```

   `livecheck` follows GitHub Latest (`:github_latest` in the cask). It reports the cask current when `version` matches that tag.

## What the cask runs

install4j is started with `-q -dir #{appdir}/jAER` (usually `/Applications/jAER`). `preflight` runs `xattr -cr` on the installer app so Gatekeeper quarantine does not kill the stub before `-q`. `postflight` writes `.jaer-packaged-install` (hides in-app **Download and install**) and a `jAER.app` symlink next to that folder. `depends_on formula: "libusb"` is for live USB on Apple Silicon. Upgrade with `brew upgrade --cask jaer`.

## Test a cask before the tap moves

Install a cask from a tap. A personal tap stays off the public repo:

```bash
brew tap-new tobidelbruck/jaer
cp packaging/homebrew/Casks/jaer.rb "$(brew --repo tobidelbruck/jaer)/Casks/"
HOMEBREW_NO_AUTO_UPDATE=1 brew install --cask --yes tobidelbruck/jaer/jaer
```

To try an `-rc` DMG, change `url` and `sha256` only in that personal copy.

## Graduate to homebrew/cask

After URLs and checksums have stayed stable for a couple of releases, open a PR to [Homebrew/homebrew-cask](https://github.com/Homebrew/homebrew-cask). Official casks reject `:no_check` SHA256. Until that PR merges, users tap `sensorsini/jaer`.
