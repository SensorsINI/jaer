# Releasing jAER

Production installers are built on **GitHub-hosted runners** when you **push a git tag**. There is no Mini, no SSH, and no `ant release`. Do **not** `gh workflow run` [`.github/workflows/release.yml`](../.github/workflows/release.yml) on `master`.

| What users get | Where | Who writes it |
|----------------|-------|----------------|
| Installers + sample zip | [GitHub Releases](https://github.com/SensorsINI/jaer/releases) (`/releases/latest/download/…` after Latest) | `release.yml` assemble (and copy of the zip from [`sample-data-current`](https://github.com/SensorsINI/jaer/releases/tag/sample-data-current)) |
| In-app updater descriptor | [`updates.xml`](../updates.xml) on `master` | `publish-release` job (public tags only) |
| Download page | [jaerproject.org](https://jaerproject.org) | [GitHub Pages](../.github/workflows/pages.yml) from [`website/`](../website/) — [DNS](../website/README.md). Install steps: [jaerproject.org/install/](https://jaerproject.org/install/). Testers: **Download Snapshot** from the moving [`snapshot`](https://github.com/SensorsINI/jaer/releases/tag/snapshot) prerelease |
| Python client | [PyPI pyjaer](https://pypi.org/project/pyjaer/) | Manual `ant pyjaer-publish` after the public jAER release. Tagging does **not** upload PyPI |

`updates.xml` `baseUrl` is always `https://github.com/SensorsINI/jaer/releases/latest/download/`. The in-app checker reads that file on `master`, then downloads `baseUrl` + `fileName`. **Latest** and `updates.xml` must move together (the Approve step below).

## Pipeline

Pushing a tag that matches `N.N.N` or `N.N.N-rc.N` (no `v` prefix) runs [Release](https://github.com/SensorsINI/jaer/actions/workflows/release.yml):

```mermaid
flowchart TB
  tag(["git push tag<br/>N.N.N-rc.N or N.N.N"]) --> preflight
  preflight --> linux
  preflight --> windows["windows / build-and-sign"]
  preflight --> macos["macos / notarize"]
  linux --> assemble
  windows --> assemble
  macos --> assemble
  assemble --> pub["publish-release"]
  assemble --> site["landing-page<br/>(rc immediately)"]
  pub --> sitePub["landing-page<br/>(after Approve)"]
```

![GitHub Actions graph for a 3.5.2-rc run](../release-notes/3.5.2/jaer-release-flow.png)

`publish-release` is **skipped** on `-rc` tags (grey node). On a **public** tag it waits until you approve the [publish-release](https://github.com/SensorsINI/jaer/settings/environments/publish-release) environment on that Actions run. Do not publish the draft from the Releases page. That would skip `updates.xml`, the landing-page job and the APT handoff.

**APT uses the same release approval.** With `JAER_APT_ENABLED=true`, approval also authorizes the assembled amd64 installer. The job compares its SHA-256 with the draft asset, publishes Latest and dispatches `signing.yml` on SensorsINI/jaer-apt main. No second deployment approval is needed. RC and non-enrolling builds skip the handoff. Signing runs asynchronously. Check the [publisher run](https://github.com/SensorsINI/jaer-apt/actions/workflows/signing.yml) separately. If dispatch fails after publication, retry there with the original numeric Release run ID as `release_run` and leave `rehearse` unchecked.

Before enabling enrollment, store `JAER_APT_DISPATCH_TOKEN` in the existing `publish-release` environment. Limit this credential to Actions write on SensorsINI/jaer-apt. The signing secrets stay exclusively in the publisher. Keep enrollment off during development. Follow the [publisher runbook](https://github.com/SensorsINI/jaer-apt#first-deployment-and-operation) for bootstrap and deployment. Verify the signed empty feed on clean clients before enabling enrollment. After rollout the publisher renews the existing package set automatically. Check the publisher’s HTTPS smoke test after each release.

| Job | Runner | What | Details |
|-----|--------|------|---------|
| preflight | ubuntu | `VERSION.txt` matches the public version of the tag; [`release-notes/jaer-<public>-release-notes.md`](../release-notes/) exists | [release.yml](../.github/workflows/release.yml) |
| linux | ubuntu-latest | amd64 `.deb` and standalone x86_64 `.rpm` | [build-linux.yml](../.github/workflows/build-linux.yml) |
| windows | windows-latest | Azure-signed `.exe` (publisher **Tobias Delbruck**) | [build-win-sign.yml](../.github/workflows/build-win-sign.yml), [Azure Artifact Signing](../packaging/azure-artifact-signing.md) |
| macos | macos-latest | notarized Intel + Apple Silicon `.dmg` | [build-macos-notarize.yml](../.github/workflows/build-macos-notarize.yml), [macOS notarization](../packaging/macos-notarization.md) |
| assemble | ubuntu | attaches five installers + copies `jaer-sample-data.zip`; **rc** → published **prerelease** (not Latest); **public** → **draft** | needs [sample-data-current](https://github.com/SensorsINI/jaer/releases/tag/sample-data-current) |
| publish-release | ubuntu | writes `updates.xml` to `master`, then marks the draft public and Latest | skipped on `-rc`; waits for a required reviewer on environment [publish-release](https://github.com/SensorsINI/jaer/settings/environments/publish-release) |
| landing-page | ubuntu | queues [Deploy landing page](https://github.com/SensorsINI/jaer/actions/workflows/pages.yml) on `master` (rebakes `latest.json` for [jaerproject.org](https://jaerproject.org)) | after assemble on **rc**; after Approve on **public**. Needed because `GITHUB_TOKEN` does not fire Pages’ `release: published` |

install4j project: [`install4j/README.md`](../install4j/README.md) / [`jaer.install4j`](../install4j/jaer.install4j). JDK **25**.

## Each new public version (example: 3.5.2)

Work on `master`. `VERSION.txt` is the **public** number (`3.5.2`), never `3.5.2-rc.0`.

1. **Notes** — add [`release-notes/jaer-3.5.2-release-notes.md`](../release-notes/jaer-3.5.2-release-notes.md) (name must be `jaer-<public>-release-notes.md`). Link install steps to [jaerproject.org/install/](https://jaerproject.org/install/); do not paste the OS how-to again. Commit and push `master`.
2. **Version** — set [`VERSION.txt`](../VERSION.txt) to `3.5.2`. Commit and push `master`.
3. **Sample zip** — only if recordings changed, or the durable Release is missing. On a box that has `jaerSampleData/*.aedat4`:

   ```text
   ant upload-sample-data-current
   gh release view sample-data-current
   ```

   Full pack/Help-menu notes: [`README-sample-data.md`](README-sample-data.md). Never mark that Release Latest.
4. **Candidate tag** — annotated, on the commit you want testers to run:

   ```text
   git tag -a 3.5.2-rc.0 -m "jAER 3.5.2-rc.0"
   git push origin 3.5.2-rc.0
   ```

5. **Watch** [Release](https://github.com/SensorsINI/jaer/actions/workflows/release.yml) until assemble is green (~10 min). Assets land on [the prerelease](https://github.com/SensorsINI/jaer/releases/tag/3.5.2-rc.0): `jAER_windows-x64_3_5_2.exe`, `jAER_macos_3_5_2.dmg`, `jAER_macos_aarch64_3_5_2.dmg`, `jAER_linux-amd64_3_5_2.deb`, `jaer-3.5.2-1.x86_64.rpm`, `jaer-sample-data.zip`. **Refresh jaerproject.org** then queues [Deploy landing page](https://github.com/SensorsINI/jaer/actions/workflows/pages.yml); **Download Prerelease** should show this rc.
6. **Test** those installers (GitHub prerelease or jaerproject.org). Latest and in-app update stay on the previous public release until step 9.
7. **Bugs** — fix on `master`, then a **new** tag `3.5.2-rc.1` (never move `3.5.2-rc.0`). Repeat 4–6.
8. **Promote** the winning SHA (same commit as the rc you keep):

   ```text
   git rev-parse 3.5.2-rc.0
   git tag -a 3.5.2 <that-sha> -m "jAER 3.5.2"
   git push origin 3.5.2
   ```

   Wait for assemble (Release is a **draft**). Download links in the notes 404 until this draft is published.
9. **Approve the waiting deployment.** Open [Actions → Release](https://github.com/SensorsINI/jaer/actions/workflows/release.yml), open the run for this tag (it stays yellow on **publish-release**), and click **Review deployments**. Check **publish-release**, then **Approve and deploy**. There is no `ant` target and no `gh` command for this step. Required reviewer: the GitHub user **tobidelbruck**. That job commits `updates.xml` to `master` and runs `gh release edit <tag> --draft=false --latest`, which is what makes `/releases/download/<tag>/…` work. Check [Releases](https://github.com/SensorsINI/jaer/releases), in-app **Help → Check for updates**, and [jaerproject.org](https://jaerproject.org).
10. **pyjaer on PyPI.** After Latest is the public `3.5.2` installers, publish pyjaer with that same version. Tagging does not do this. Details: [pyjaer with each jAER release](#pyjaer-with-each-jaer-release).
11. **Package managers.** After Latest is this public tag, update winget and Homebrew from that tag’s installers. Skip `-rc` tags: the public tag rebuilds the exe and DMGs, so an rc hash will not match Latest. Where to go: [Package managers](#package-managers).
12. **Software comparison.** After Latest is this public tag, update [`docs/event-sensor-software-comparison-table.md`](event-sensor-software-comparison-table.md) and the README excerpt. Follow [How to update](event-sensor-software-comparison-table.md#how-to-update). Set jAER **Last release** to this version, recheck the other packages’ public release pages, and bump **Last reviewed**. Skip `-rc` tags.

## Installer checksum in the release notes

Starting with 3.10.1, keep `{{JAER_DEB_SHA256}}` in the Debian installer row and use stable download links in the source Markdown. The Release workflow hashes the final `.deb` in `dist` before creating or updating the release. RCs use the same template with download links pointing to the RC tag.

After the assets are uploaded, `ant upload-release-notes` takes the SHA-256 from the exact uploaded asset for that tag. If GitHub omits the digest, the renderer downloads that asset to temporary storage and hashes it. Missing or ambiguous assets and malformed digests stop the body update. Editing the template and re-uploading notes keeps the placeholder in the source. Override the default tag from VERSION.txt with `-Djaer.upload.tag=3.10.1` or an RC tag. Use GitHub CLI and Python 3.8+ (`py` on Windows, `python3` on Unix, or `-Djaer.notes.python=...`).

For a local draft before the build, run `python3 scripts/render-release-notes.py --tag 3.10.1 --notes release-notes/jaer-3.10.1-release-notes.md --preview --output preview.md`. This marks the checksum as pending. A SHA-256 comparison checks file integrity. It does not sign the installer.

## pyjaer with each jAER release

From the next public jAER after **3.9.0**, the PyPI version matches the jAER installer: jAER `3.9.1` ships with `pyjaer==3.9.1`. Users can then `uv pip install pyjaer==3.9.1` for that installer. `pip install pyjaer` still installs the newest package.

**3.9.0 stays paired with pyjaer `0.1.0`.** Do not republish or yank `0.1.0`. Live 3.9.0 uses `EventWindows` / `EventCountFrames` and `frames()`. Later pyjaer talks to later jAER.

Publish pyjaer for **every public** jAER release, even when the Python client did not change. A matching version with no API change is still useful: the changelog says so, and the pin `pyjaer==N.N.N` exists.

Do **not** upload PyPI from an `-rc` tag, from `snapshot`, or before Approve. Testers of an rc use that commit: `uv pip install -e pyjaer`.

### Before the candidate tag

On `master`, with the public number already in `VERSION.txt`:

1. Set [`pyjaer/pyproject.toml`](../pyjaer/pyproject.toml) `version` to that same public number (`3.5.2` in the example above). Do not put `-rc` in the PyPI version.
2. Update [`pyjaer/CHANGELOG.md`](../pyjaer/CHANGELOG.md). If Python changed, list the client changes. If Python did not change, add a section such as: `No client API change. Version matches jAER 3.5.2.`
3. Mention the matching pyjaer pin in the jAER release notes.
4. Commit and push `master` with the other release prep.

If Python must ship between jAER installers, use a fourth part (`3.5.2.1`) and say which jAER it needs. Prefer waiting for the next jAER number when the live protocol changed.

### After Approve

When [Releases](https://github.com/SensorsINI/jaer/releases) shows the public installers as Latest, publish pyjaer from this checkout. Tagging and Approve do not upload PyPI.

#### Before `ant pyjaer-publish`

Do these in the **same shell** that will run Ant. A local desktop is not a trusted-publishing environment. `uv publish` reads `UV_PUBLISH_TOKEN` (or `--token`). It does **not** read `uv auth login`. That login is for fetching packages. If the token is missing, the build can succeed and the upload fails with `Trusted publishing failed` / `No OIDC token discovered` and `Missing credentials`. `uv auth login pypi` can still print `Stored credentials` in that same shell.

1. Confirm Latest is this public jAER, not an `-rc` and not the previous version. `pyjaer/pyproject.toml` `version` matches that public number. [`CHANGELOG.md`](../pyjaer/CHANGELOG.md) has a section for that number.
2. Confirm https://pypi.org/project/pyjaer/ does **not** already list this version. PyPI will not replace a version that already exists. A failed upload that never reached PyPI can be retried with the same number.
3. `uv` is on `PATH` (`uv --version`).
4. Put a PyPI **API token** in **this** shell. The token starts with `pypi-`. A PyPI account username and password are not enough: PyPI publishing wants the token. Create or copy the token at [PyPI account tokens](https://pypi.org/manage/account/token/). Scope it to the `pyjaer` project. Do not put the token in the repo, in Ant, in a commit, or in these notes.

   PowerShell, this window only. A new window does not inherit it.

   ```text
   $env:UV_PUBLISH_TOKEN = "pypi-..."
   ```

   bash:

   ```text
   export UV_PUBLISH_TOKEN=pypi-...
   ```

5. From the jAER root, on the released commit:

   ```text
   ant pyjaer-publish
   ```

   That target builds, then uploads. `ant pyjaer-build` alone does not upload.
6. Check https://pypi.org/project/pyjaer/ shows the new version.
7. Smoke-install into a clean environment, not the checkout `.venv`. Use the version you just published (`3.10.0` here). `3.5.2` is only the example earlier in this page; PyPI has no `pyjaer==3.5.2`.

   PowerShell does not expand `%TEMP%`. That text becomes a folder named `%TEMP%` inside the current directory. Use `$env:TEMP`.

   ```powershell
   $smoke = Join-Path $env:TEMP "pyjaer-smoke"
   uv venv --python ">=3.11" $smoke
   uv pip install --python (Join-Path $smoke "Scripts\python.exe") "pyjaer==3.10.0"
   & (Join-Path $smoke "Scripts\python.exe") -c "import pyjaer; print(pyjaer.__file__)"
   ```

   bash:

   ```bash
   uv venv --python ">=3.11" /tmp/pyjaer-smoke
   uv pip install --python /tmp/pyjaer-smoke/bin/python pyjaer==3.10.0
   /tmp/pyjaer-smoke/bin/python -c "import pyjaer; print(pyjaer.__file__)"
   ```

Token storage, TestPyPI, and dry-run details: [`pyjaer/README-pyjaer-pypi.md`](../pyjaer/README-pyjaer-pypi.md).

## Snapshot (moving tester build)

Pushing code to `master` queues [Snapshot](https://github.com/SensorsINI/jaer/actions/workflows/snapshot.yml). Each qualifying push cancels the previous run and restarts an **eight-hour quiet period**. GitHub waits before assigning a runner. Keep the `snapshot-quiet-period` environment wait timer and the workflow's `QUIET_MINUTES` at 480. Manual runs bypass the wait and retain the check for an already-built commit.

After the wait, Snapshot rebuilds the signed installers, including `jAER_linux-amd64_*.deb`, if `master` moved since the last snapshot. The lightweight tag **`snapshot`** is force-moved. Upload uses `--clobber` for identical filenames, then deletes any other installer still attached to that Release. It is never Latest and does not write `updates.xml`. Help → Check for updates stays on Stable.

Doc-only and `website/` pushes do not start a snapshot. Manual run: **Actions → Snapshot → Run workflow**. jaerproject.org shows **Download Snapshot** (short SHA + date) when that Release is ahead of Latest.

## Tags are immutable

- **Never** delete, move, or retag `N.N.N` or `N.N.N-rc.N`. A bad candidate is a new `-rc.N`. A bad public release is `N.N.(N+1)` from a new SHA.
- The **`snapshot`** tag is the exception: it is meant to move.
- Do not tag an old public version that already exists (for example do not tag `3.5.0` again).
- Do not use `ant create-draft-release` for this pipeline (it tags `VERSION.txt` as a public number).

## OS dry runs (no GitHub Release)

Artifacts only. Safe while Latest is still an older version:

```text
gh workflow run build-macos-notarize.yml
gh workflow run build-linux.yml
gh workflow run build-win-sign.yml
```

Local unsigned smoke (existing `dist/jAER.jar`): `ant install4j-win` / `install4j-linux` / `install4j-macos`. Output is gitignored `currentInstallers/<VERSION.txt>/`. See [`install4j/README.md`](../install4j/README.md).

## Later / backup

| Task | Link |
|------|------|
| Change recordings after a release | [`README-sample-data.md`](README-sample-data.md) — `ant upload-sample-data-current`, then a new `-rc` so assemble copies the new zip |
| Drop old GitHub assets | [`scripts/prune-old-release-assets.ps1`](../scripts/prune-old-release-assets.ps1) |
| Mini notarization fallback | [`packaging/macos-notarization.md`](../packaging/macos-notarization.md) |

Do **not** `ant upload-installers` over a Release that `release.yml` already filled. Do **not** `ant upload-installers-clobber-windows` after Azure has signed.

## Package managers

Approving **publish-release** publishes GitHub Latest and `updates.xml`. Update winget and Homebrew from that same public tag. Hash the public-tag exe and DMGs. The public tag rebuilds those files.

The Linux `.deb` is already a Release asset from assemble. Install notes: [`packaging/deb/README.md`](../packaging/deb/README.md). Overview of all channels: [`packaging/README.md`](../packaging/README.md).

### winget

`winget install SensorsINI.jAER` reads Microsoft’s catalog, not the GitHub Release. After jAER is Latest, that catalog still names the previous version until a pull request to [microsoft/winget-pkgs](https://github.com/microsoft/winget-pkgs) is merged.

From the jAER repo root, after GitHub Latest is this public tag:

```text
ant winget-manifests
ant winget-pr
```

`winget-manifests` hashes the Latest exe and writes `packaging/winget/<version>/`. `winget-pr` opens a **draft** catalog PR from your winget-pkgs fork (`WINGET_PKGS` or `%USERPROFILE%\winget-pkgs`). Review that draft, then mark it ready on GitHub. Neither target commits the jAER repo. `ant winget-update` is the same two steps in one command. Hand steps and the fork setup: [`packaging/winget/README.md`](../packaging/winget/README.md). An `-rc` exe has a different hash.

### Homebrew

`brew install --cask jaer` reads the tap [SensorsINI/homebrew-jaer](https://github.com/SensorsINI/homebrew-jaer), not the GitHub Release. After jAER is Latest, that tap still names the previous version until the cask is updated.

From the jAER repo root, after GitHub Latest is this public tag:

```text
ant homebrew-cask
ant homebrew-pr
```

`homebrew-cask` hashes both Latest DMGs and writes `packaging/homebrew/Casks/jaer.rb`. That step runs on Windows. `homebrew-pr` opens a **draft** PR on the tap. Review that draft, then mark it ready on GitHub. Neither target commits the jAER repo. `ant homebrew-update` is the same two steps in one command. `brew audit` and `brew upgrade` still need a Mac. Hand steps: [`packaging/homebrew/README.md`](../packaging/homebrew/README.md). An `-rc` DMG has a different hash.
