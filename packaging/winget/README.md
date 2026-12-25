# winget (Windows)

[winget](https://learn.microsoft.com/en-us/windows/package-manager/winget/) installs jAER from the public catalog [microsoft/winget-pkgs](https://github.com/microsoft/winget-pkgs). The catalog stores three small YAML files. Microsoft’s bots download the exe from `InstallerUrl` and check `InstallerSha256`. After the PR merges:

```text
winget install SensorsINI.jAER
winget upgrade SensorsINI.jAER
```

Package identifier: `SensorsINI.jAER` (x64 only, install4j media id 26). Catalog folder: `manifests/s/SensorsINI/jAER/<version>/`. The same three files are kept in this repo under `packaging/winget/<version>/`.

GitHub Latest and `updates.xml` are a separate step. Run the list below only after that public tag is [Latest](https://github.com/SensorsINI/jaer/releases/latest). Tag pipeline: [`docs/README-releasing-tagging.md`](../../docs/README-releasing-tagging.md).

## Prerequisite: winget-pkgs fork clone

The catalog PR is opened from a GitHub fork of [microsoft/winget-pkgs](https://github.com/microsoft/winget-pkgs). The jAER fork is [tobidelbruck/winget-pkgs](https://github.com/tobidelbruck/winget-pkgs). Keep a local clone of that fork on the Windows machine that opens the PR. Leave the clone outside Dropbox. The catalog repo is large, and Dropbox plus Git produces conflicted copies. The durable YAML stays in this jAER repo under `packaging/winget/<version>/`.

Once per machine, in Windows PowerShell 5.1:

```powershell
git clone --filter=blob:none --sparse https://github.com/tobidelbruck/winget-pkgs.git C:\Users\tobid\winget-pkgs
Set-Location C:\Users\tobid\winget-pkgs
git sparse-checkout set manifests/s/SensorsINI
git remote add upstream https://github.com/microsoft/winget-pkgs.git
```

`origin` stays the fork. `upstream` is Microsoft’s catalog. Sparse checkout keeps only `manifests/s/SensorsINI`. `ant winget-pr` looks for that clone at `WINGET_PKGS`, then `-Dwinget.pkgs.dir=...`, then `%USERPROFILE%\winget-pkgs`.

## After each public release

Run this in **Windows PowerShell 5.1** (`powershell.exe`), the default host on Windows 11, from the jAER repo root. GitHub Latest must already be this public tag. The public tag rebuilds the installer, so a hash from an `-rc` asset will not match Latest.

The Ant targets do the download, hash, YAML edit, validate, and catalog PR:

```text
ant winget-manifests
ant winget-pr
ant winget-update
```

`winget-manifests` writes `packaging/winget/<VERSION.txt>/` from the previous folder that already has a real SHA256, then runs `winget validate`. It does not commit. Dry run: `ant "-Dwinget.whatif=true" winget-manifests`.

`winget-pr` copies those YAML files into the [tobidelbruck/winget-pkgs](https://github.com/tobidelbruck/winget-pkgs) clone from the prerequisite above and opens one **draft** PR titled `Update: SensorsINI.jAER to <ver>`. Review that draft on GitHub, then mark it ready for review. The target commits and pushes in the fork only. Commit `packaging/winget/<ver>/` in the jAER repo yourself. Dry run: `ant "-Dwinget.whatif=true" winget-pr`.

`winget-update` is a convenience target: it runs `winget-manifests`, then `winget-pr`. Use the two separate targets when you want to inspect the YAML before the draft PR.

The numbered list below is the same process by hand. Set `$ver` to the public tag. Set `$prev` to the newest `packaging\winget` folder that already has a real `InstallerSha256`. Leave `packaging\winget\3.5.2` alone; its hash is still 64 zeros.

The exe name uses underscores: tag `3.10.0` is `jAER_windows-x64_3_10_0.exe`. Stop if a `git` or `gh` line returns a non-zero `$LASTEXITCODE`.

1. **Confirm the release.** The tag is public (the Actions publish-release job has been approved). The exe is signed by **Tobias Delbruck** ([Azure Artifact Signing](../azure-artifact-signing.md)). `$releaseDate` is the `ReleaseDate` value (`YYYY-MM-DD`).

   Quote the `--json` field list. A bare comma is PowerShell’s array operator, so `gh` would see separate arguments and reject them.

   ```powershell
   $repo = (Get-Location).Path
   $ver = "3.10.0"
   $prev = "3.8.0"
   $prevDir = Join-Path $repo "packaging\winget\$prev"
   if (-not (Test-Path -LiteralPath $prevDir)) {
       throw "Current directory is not the jAER repo root (missing packaging\winget\$prev)"
   }
   $rel = gh release view $ver -R SensorsINI/jaer --json "tagName,isDraft,isPrerelease,publishedAt" | ConvertFrom-Json
   $releaseDate = ([string]$rel.publishedAt).Substring(0, 10)
   "draft={0} prerelease={1} date={2}" -f $rel.isDraft, $rel.isPrerelease, $releaseDate
   ```

   `draft` and `prerelease` are both `False`.

2. **Download the exe and hash it.** `Get-FileHash` returns uppercase. The manifest pattern is lowercase hex, so `.ToLower()` is the value you paste. The `-f` form keeps `.exe` literal; `"...$us.exe"` would read `$us.exe` as a property.

   ```powershell
   $us = $ver -replace '\.', '_'
   $file = "jAER_windows-x64_{0}.exe" -f $us
   $url = "https://github.com/SensorsINI/jaer/releases/download/{0}/{1}" -f $ver, $file
   $dir = Join-Path $env:TEMP "jaer-$ver"
   New-Item -ItemType Directory -Path $dir -Force | Out-Null
   gh release download $ver -R SensorsINI/jaer -D "$dir" --clobber -p $file
   if ($LASTEXITCODE -ne 0) { throw "gh release download failed" }
   $hash = (Get-FileHash -Algorithm SHA256 -Path (Join-Path $dir $file)).Hash.ToLower()
   $url
   $hash
   ```

3. **Copy the previous manifests.** Create the destination first. `Copy-Item -Recurse` onto a folder that does not exist yet is unreliable in Windows PowerShell 5.1.

   ```powershell
   $dst = Join-Path $repo "packaging\winget\$ver"
   New-Item -ItemType Directory -Path $dst -Force | Out-Null
   Copy-Item -Path (Join-Path $prevDir "*") -Destination $dst
   ```

4. **Edit the three YAML files** in `packaging\winget\$ver`.

   | File | Set |
   |------|-----|
   | `SensorsINI.jAER.yaml` | `PackageVersion` to `$ver` |
   | `SensorsINI.jAER.installer.yaml` | `PackageVersion`, `ReleaseDate` (`$releaseDate`), `InstallerUrl` (`$url`), `InstallerSha256` (`$hash`), and the SHA256 comment |
   | `SensorsINI.jAER.locale.en-US.yaml` | `PackageVersion`, and `ReleaseNotesUrl` to `https://github.com/SensorsINI/jaer/releases/tag/$ver` |

   Pin `/releases/download/<tag>/`. `/releases/latest/download/` moves out from under the hash.

   Leave these as copied: `ManifestVersion: 1.28.0`, the `schema.json` comment on that same version, `Publisher: Tobias Delbruck`, `Architecture: x64`, and `InstallerSwitches` (`-q`, and `-q -splash "Installing jAER"`). winget-pkgs rejects schema 1.6.0. `winget validate` on the client still accepts 1.6.0, so the file contents are the check that matters.

5. **Validate.**

   ```powershell
   winget validate --manifest (Join-Path $repo "packaging\winget\$ver")
   if ($LASTEXITCODE -ne 0) { throw "winget validate failed" }
   ```

   Optional local install, before the PR: `winget install --manifest (Join-Path $repo "packaging\winget\$ver")`.

6. **Commit the new folder** in the jAER repo.

   ```powershell
   Set-Location $repo
   git add -- "packaging/winget/$ver"
   git commit -m "Add winget manifests for jAER $ver."
   ```

7. **Open a draft catalog PR** from your fork of [microsoft/winget-pkgs](https://github.com/microsoft/winget-pkgs). One open PR for this package. Title: `Update: SensorsINI.jAER to 3.10.0`. Review the draft, then mark it ready for review. Last merged update: [PR 492030](https://github.com/microsoft/winget-pkgs/pull/492030) (3.8.0). First package: [PR 442111](https://github.com/microsoft/winget-pkgs/pull/442111) (3.7.0).

   The fork clone on this Windows machine is `C:\Users\tobid\winget-pkgs` ([Prerequisite](#prerequisite-winget-pkgs-fork-clone)). `gh pr create` has to run inside that clone so the head branch is the fork, not jAER. Fetch `upstream master` and branch from that ref. Do not `git pull` the fork `master`: a stale fork prints every catalog file that changed. `Pop-Location` returns you to the jAER repo.

   ```powershell
   $pkgs = "C:\Users\tobid\winget-pkgs"
   Push-Location $pkgs
   git sparse-checkout set manifests/s/SensorsINI
   if ($LASTEXITCODE -ne 0) { Pop-Location; throw "git sparse-checkout failed" }
   git fetch --quiet upstream master
   if ($LASTEXITCODE -ne 0) { Pop-Location; throw "git fetch upstream master failed" }
   git switch --quiet -c "SensorsINI.jAER-$ver" upstream/master
   if ($LASTEXITCODE -ne 0) { Pop-Location; throw "git switch -c failed" }
   $dest = Join-Path $pkgs "manifests\s\SensorsINI\jAER\$ver"
   New-Item -ItemType Directory -Path $dest -Force | Out-Null
   Copy-Item -Path (Join-Path $repo "packaging\winget\$ver\*") -Destination $dest
   git add -- "manifests/s/SensorsINI/jAER/$ver"
   git commit -m "Update SensorsINI.jAER to $ver."
   if ($LASTEXITCODE -ne 0) { Pop-Location; throw "git commit failed" }
   git push -u origin HEAD
   if ($LASTEXITCODE -ne 0) { Pop-Location; throw "git push failed" }
   gh pr create --draft --repo microsoft/winget-pkgs --title "Update: SensorsINI.jAER to $ver" --body "Update SensorsINI.jAER to $ver from the public GitHub release exe. ManifestVersion 1.28.0. Validated with winget validate --manifest."
   if ($LASTEXITCODE -ne 0) { Pop-Location; throw "gh pr create failed" }
   Pop-Location
   ```

   `wingetcreate update SensorsINI.jAER -v $ver -u $url` can draft this folder. WingetCreate 1.12.13 writes `ManifestVersion: 1.6.0`. Set `1.28.0` in each YAML and in the schema comment, then `winget validate --manifest`, before pushing. A later `wingetcreate submit` will overwrite that 1.28.0 manifest with 1.6.0 if you let it regenerate the files.

8. **After the bots pass and the PR merges**, on a machine that already has an older jAER from winget:

   ```powershell
   winget source update
   winget upgrade SensorsINI.jAER
   ```

   While the PR is open, leave that GitHub release exe in place. Replacing the file changes the hash the bots already checked; ship a new commit with the new SHA256 instead.

## Values that stay

`Publisher` is **Tobias Delbruck**, the Azure Public Trust name on the signed exe. install4j’s company field (`Sensors Group - Inst. of Neuroinformatics…`) is what Apps & Features often shows. If `winget upgrade` stops matching after a real install, add `AppsAndFeaturesEntries` for that ARP Publisher and DisplayName. Keep the YAML publisher equal to the signature.

Silent and silent-with-progress both pass install4j `-q`. `-splash` is valid together with `-q`. A splash title alone leaves the GUI waiting, and the unattended winget check fails. An unattended install writes `.jaer-packaged-install` in the install directory, which hides in-app **Download and install**. Those installs move forward with `winget upgrade SensorsINI.jAER`.
