# jAER distribution packaging

Installers are **GitHub Release assets** (`jAER_windows-x64_*.exe`, Intel `jAER_macos_*.dmg`, Apple Silicon `jAER_macos_aarch64_*.dmg` from media id 39, `jAER_unix_*.sh`, and from 3.5.3 `jAER_linux-amd64_*.deb`). Each file is ~200 MB (bundled [Adoptium](https://adoptium.net/) Temurin 25; per-OS OpenCV), which is within GitHub’s 2 GiB-per-asset limit. Keep binaries for the latest 2–3 releases; prune older assets with `scripts/prune-old-release-assets.ps1`. The install4j project is [`../install4j/jaer.install4j`](../install4j/jaer.install4j). Release steps: [`../docs/README-releasing-tagging.md`](../docs/README-releasing-tagging.md). Windows Authenticode: [Azure Artifact Signing](azure-artifact-signing.md) (Public Trust, publisher **Tobias Delbruck**; `ant azure-sign-ci`).

| Channel | Status | Details |
|---------|--------|---------|
| GitHub Releases + in-app updater | Primary | install4j standalone update downloader (`updater`) |
| [winget](winget/) | Catalog `SensorsINI.jAER` (manifests through 3.8.0) | After each public Latest tag: `ant winget-manifests` then `ant winget-pr` (draft catalog PR). Details: [winget/README.md](winget/README.md). Publisher **Tobias Delbruck**. |
| [Homebrew cask](homebrew/) | Tap [`SensorsINI/homebrew-jaer`](https://github.com/SensorsINI/homebrew-jaer) | After each public Latest tag: `ant homebrew-cask` then `ant homebrew-pr` (draft tap PR). Details: [homebrew/README.md](homebrew/README.md). Later: `homebrew/cask`. |
| Linux `.deb` | CI media; first release asset **3.5.3** | [deb/](deb/) — `wget` + `sudo apt install ./file.deb`. Keep the Unix `.sh`. No apt repo. |
| macOS notarization | GitHub Actions (`macos-latest`) | [macos-notarization.md](macos-notarization.md) — Environment `macos-notarize`; Mini is fallback |

Update winget and the Homebrew tap from the public tag that is GitHub Latest. The public tag rebuilds the installers, so hash that tag’s exe and DMGs. Numbered steps: [winget/README.md](winget/README.md), [homebrew/README.md](homebrew/README.md).

Package-manager installs drop a marker file named `.jaer-packaged-install` in the jAER installation directory so the in-app **Download and install** button is hidden. Homebrew `postflight` writes it. An unattended install4j run (winget `--silent`) writes it too. The `.deb` postinst writes it under `/opt/jAER`. Those users run `winget upgrade SensorsINI.jAER`, `brew upgrade --cask jaer`, or install a newer `.deb`.
