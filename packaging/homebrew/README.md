# Homebrew cask (macOS)

The cask is [`Casks/jaer.rb`](Casks/jaer.rb). The tap users install from is [SensorsINI/homebrew-jaer](https://github.com/SensorsINI/homebrew-jaer) (`brew tap sensorsini/jaer`). This folder is the copy in the jAER repo. Brew reads the tap, so each release updates both files.

A **cask** installs a finished GUI app from a DMG. jAER is a cask, so every command uses `--cask`. A **tap** is the GitHub repo Homebrew searches besides the official catalogs. Org `SensorsINI` and repo `homebrew-jaer` are the tap `sensorsini/jaer`.

```bash
brew tap sensorsini/jaer
brew trust --cask sensorsini/jaer/jaer   # once per machine, Homebrew 6+
brew install --cask jaer
brew upgrade --cask jaer
```

Homebrew 6 and later refuse the short name until that cask is trusted. The notarized DMG does not satisfy the check. `brew install --cask sensorsini/jaer/jaer` trusts only this cask.

GitHub Latest and `updates.xml` are a separate step. Run the list below only after that public tag is [Latest](https://github.com/SensorsINI/jaer/releases/latest). Tag pipeline: [`docs/README-releasing-tagging.md`](../../docs/README-releasing-tagging.md). There is no helper script for this update (`scripts/` has no Homebrew target). The ant `homebrew` targets in `build.xml` only locate `libusb` on Apple Silicon.

## After each public release

On a Mac, from the jAER repo, in one shell (the `ver` variable is reused below). Set `ver` to the public tag (`3.9.0`). The cask builds the DMG names from that string: `3.9.0` fetches `jAER_macos_aarch64_3_9_0.dmg` and `jAER_macos_3_9_0.dmg`. Hash those public-tag files. The public tag rebuilds the DMGs, so a hash from an `-rc` asset will not match Latest.

1. **Confirm the release** is public and both DMGs are notarized (`spctl` / stapler; [macos-notarization.md](../macos-notarization.md)).

   ```bash
   ver=3.9.0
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

3. **Confirm the installer app name** when install4j’s `installerName` may have changed. Expect `jAER 3.9.0 Installer.app` (media 38/39: `jAER ${compiler:sys.version} Installer`).

   ```bash
   hdiutil attach "$dir/jAER_macos_aarch64_${us}.dmg"
   ls /Volumes/jAER*
   hdiutil detach "/Volumes/<name from ls>"
   ```

   An `-rc` DMG is enough for this name check. It is the wrong file for the SHA256 in step 2.

4. **Edit** [`Casks/jaer.rb`](Casks/jaer.rb):

   - `version "3.9.0"`
   - `sha256` inside `on_arm` (aarch64 DMG)
   - `sha256` inside `on_intel` (Intel DMG)
   - the comment that names the version and the installer `.app`

   The `url` lines already use `#{version}` and `version.tr(".", "_")`. Leave them. If step 3 showed a different `.app` name, change `installer_app` and the `xattr` path in `preflight_steps` to that name.

5. **Commit** `packaging/homebrew/Casks/jaer.rb` in the jAER repo.

6. **Push the same file to the tap.**

   ```bash
   tap="${TMPDIR:-/tmp}/homebrew-jaer"
   rm -rf "$tap"
   git clone https://github.com/SensorsINI/homebrew-jaer.git "$tap"
   cp packaging/homebrew/Casks/jaer.rb "$tap/Casks/jaer.rb"
   git -C "$tap" add Casks/jaer.rb
   git -C "$tap" commit -m "Update jAER cask to $ver"
   git -C "$tap" push
   ```

7. **Check the tap.** `brew audit --cask --online` downloads both DMGs again and checks the SHA256 values.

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
