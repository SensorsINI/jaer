# Publishing pyjaer to PyPI

pyjaer is a library. It does not upload itself when it runs. Maintainers upload it from this checkout. The jAER installer release (`VERSION.txt`, git tag, GitHub Release) does not publish this package.

From the next public jAER after 3.9.0, publish pyjaer with every public jAER release and use the same version number. Publish even when the Python client did not change. jAER 3.9.0 stays paired with pyjaer `0.1.0`. The release checklist is [`docs/README-releasing-tagging.md`](../docs/README-releasing-tagging.md#pyjaer-with-each-jaer-release).

This is the same shape as [v2e](https://github.com/SensorsINI/v2e): a short PyPI page, `uv build`, then `uv publish`. v2e’s page is `packaging/README.md` and its metadata is `pyproject.toml`. Here the page is [packaging/README.md](packaging/README.md) and the metadata is [pyproject.toml](pyproject.toml). Ant wraps the two uv commands.

The PyPI project name `pyjaer` was unused on 15 Dec 2026. The first successful upload creates https://pypi.org/project/pyjaer/.

## What has to be true first

- [uv](https://docs.astral.sh/uv/) is on `PATH` (`uv --version`).
- The version in `pyproject.toml` has never been uploaded. PyPI will not replace a file for a version that already exists. Bump `version` before a second upload.
- jAER **3.9.0** or newer is the public installer. `launch()` reads `BUILDVERSION.txt` inside the installed jar and stops when that jar is older than 3.8.3 or has no remote-control discovery. A stock 3.8.3 installer does not have that discovery. Publishing pyjaer before the 3.9.0 installers exist sends users at a jar `launch()` will refuse.
- The PyPI page text is `packaging/README.md`. The long guide stays [README.md](README.md). Relative links in that long guide do not work on PyPI, which is why the page is the short file.

## One-time login

Create a PyPI account. For the first upload, the token has to be allowed to create a new project (an account token, not a token scoped to a project that does not exist yet). After the project exists you can replace it with a token scoped to `pyjaer`.

Do not put the token in the repo, in Ant, or in a commit.

`uv publish` reads `UV_PUBLISH_TOKEN`. It does not read `uv auth login`. That login stores credentials for fetching packages. PyPI publishing wants an API token that starts with `pypi-`, not the account username and password.

Export the token in the same shell that runs Ant. Ant inherits that environment.

```bash
export UV_PUBLISH_TOKEN=pypi-...
```

```powershell
$env:UV_PUBLISH_TOKEN = "pypi-..."
```

## Build

From the jAER repository root:

```bash
ant pyjaer-build
```

That deletes `pyjaer/dist/` and runs `uv build` in `pyjaer/`. You get an sdist and a wheel. `pyjaer/dist/` is gitignored. Open the wheel if you want to see that it contains `pyjaer/*.py` and not the jAER tree.

## Upload

```bash
ant pyjaer-publish
```

That builds, then runs `uv publish` in `pyjaer/`. uv uploads every file in `pyjaer/dist/`. The target deletes that folder first so an older build is not uploaded again.

Check https://pypi.org/project/pyjaer/ after it finishes. Install into a clean environment, not the checkout `.venv`:

```bash
uv venv --python ">=3.11" /tmp/pyjaer-smoke
uv pip install --python /tmp/pyjaer-smoke/bin/python pyjaer
/tmp/pyjaer-smoke/bin/python -c "import pyjaer; print(pyjaer.__file__)"
```

PowerShell does not expand `%TEMP%`. That creates a folder named `%TEMP%` in the current directory. Use `$env:TEMP`. Pin the version you just published:

```powershell
$smoke = Join-Path $env:TEMP "pyjaer-smoke"
uv venv --python ">=3.11" $smoke
uv pip install --python (Join-Path $smoke "Scripts\python.exe") "pyjaer==3.10.0"
& (Join-Path $smoke "Scripts\python.exe") -c "import pyjaer; print(pyjaer.__file__)"
```

## TestPyPI

Use TestPyPI when you want to see the page before the real upload. It is a different account and a different token (`uv auth login testpypi`, or `UV_PUBLISH_TOKEN` for that index). Ant does not switch indexes. From `pyjaer/`:

```bash
uv build
uv publish --publish-url https://test.pypi.org/legacy/ --check-url https://test.pypi.org/simple/
```

A version uploaded to TestPyPI still cannot be uploaded there twice. The real PyPI version is independent.

Dry run, no upload, from `pyjaer/` after `ant pyjaer-build`:

```bash
uv publish --dry-run
```

## With each public jAER release

1. Set `version` in `pyproject.toml` to the public jAER number.
2. Add the release notes to [CHANGELOG.md](CHANGELOG.md). If Python did not change, say so.
3. After the jAER installers are Latest, `ant pyjaer-build` and `ant pyjaer-publish`.

Do not upload from an `-rc` tag. Leave `VERSION.txt` as the jAER installer number.

## After a Python-only change

Prefer to wait for the next jAER release. If a PyPI upload cannot wait, use a fourth version part (`3.9.1.1`) and record which jAER it needs.
