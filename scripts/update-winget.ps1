# Create or refresh winget manifests for a public jAER release, and optionally
# open a draft microsoft/winget-pkgs pull request from a local fork clone.
# Mark that draft ready on GitHub after you review it.
#
# Usage (repo root, Windows PowerShell 5.1):
#   powershell -File scripts/update-winget.ps1
#   powershell -File scripts/update-winget.ps1 -Action Manifests
#   powershell -File scripts/update-winget.ps1 -Action Pr
#   powershell -File scripts/update-winget.ps1 -Action All
#   powershell -File scripts/update-winget.ps1 -WhatIf
#
# Version defaults to VERSION.txt. That tag must be GitHub Latest.
# Fork clone: -PkgsDir, then env WINGET_PKGS, then %USERPROFILE%\winget-pkgs.

param(
    [ValidateSet("Manifests", "Pr", "All")]
    [string]$Action = "Manifests",
    [string]$Version = "",
    [string]$Prev = "",
    [string]$PkgsDir = "",
    [switch]$WhatIf
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent (Split-Path -Parent $MyInvocation.MyCommand.Path)
Set-Location $root

function Invoke-Native([string]$File, [string[]]$Rest) {
    & $File @Rest
    if ($LASTEXITCODE -ne 0) {
        throw "$File failed with exit code $LASTEXITCODE"
    }
}

function Get-NativeOutput([string]$File, [string[]]$Rest) {
    $out = & $File @Rest
    if ($LASTEXITCODE -ne 0) {
        throw "$File failed with exit code $LASTEXITCODE"
    }
    return ($out | Out-String)
}

function Get-RepoVersion {
    $path = Join-Path $root "VERSION.txt"
    if (-not (Test-Path -LiteralPath $path)) {
        throw "VERSION.txt is missing"
    }
    return ((Get-Content -LiteralPath $path -Raw).Trim())
}

function Test-RealSha256([string]$hash) {
    return ($hash -match '^[0-9a-fA-F]{64}$' -and $hash -notmatch '^0{64}$')
}

function Get-InstallerHash([string]$dir) {
    $yaml = Join-Path $dir "SensorsINI.jAER.installer.yaml"
    if (-not (Test-Path -LiteralPath $yaml)) {
        return $null
    }
    $line = Select-String -LiteralPath $yaml -Pattern '^\s*InstallerSha256:\s*(\S+)\s*$' | Select-Object -First 1
    if ($null -eq $line) {
        return $null
    }
    return $line.Matches[0].Groups[1].Value
}

function Get-PreviousVersion([string]$ver) {
    $wingetRoot = Join-Path $root "packaging\winget"
    $candidates = @()
    Get-ChildItem -LiteralPath $wingetRoot -Directory | ForEach-Object {
        $name = $_.Name
        if ($name -notmatch '^\d+\.\d+\.\d+$') {
            return
        }
        if ($name -eq $ver) {
            return
        }
        $hash = Get-InstallerHash $_.FullName
        if (Test-RealSha256 $hash) {
            $candidates += $name
        }
    }
    if ($candidates.Count -eq 0) {
        throw "No previous packaging\winget\<version> folder with a real InstallerSha256"
    }
    return ($candidates | Sort-Object { [version]$_ } | Select-Object -Last 1)
}

function Set-YamlField {
    param(
        [Parameter(Mandatory = $true)][string]$Path,
        [Parameter(Mandatory = $true)][string]$Pattern,
        [Parameter(Mandatory = $true)][string]$Replacement
    )
    $text = Get-Content -LiteralPath $Path -Raw
    $updated = [regex]::Replace($text, $Pattern, $Replacement)
    if ($updated -eq $text -and $text -notmatch $Pattern) {
        throw "Did not find $Pattern in $Path"
    }
    $utf8 = New-Object System.Text.UTF8Encoding $false
    [System.IO.File]::WriteAllText($Path, $updated, $utf8)
}

function Find-PkgsDir([string]$explicit) {
    $candidates = @()
    if ($explicit) { $candidates += $explicit }
    if ($env:WINGET_PKGS) { $candidates += $env:WINGET_PKGS }
    $candidates += (Join-Path $env:USERPROFILE "winget-pkgs")
    foreach ($dir in $candidates) {
        if ($dir -and (Test-Path -LiteralPath (Join-Path $dir ".git"))) {
            return (Resolve-Path -LiteralPath $dir).Path
        }
    }
    throw @"
No winget-pkgs fork clone found.
Clone your fork of microsoft/winget-pkgs, then either:
  set WINGET_PKGS to that folder
  or pass -PkgsDir
  or clone to $env:USERPROFILE\winget-pkgs
Once in that clone: git remote add upstream https://github.com/microsoft/winget-pkgs.git
"@
}

function Assert-PublicLatest([string]$ver) {
    $prevEap = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    gh auth status 2>&1 | Out-Null
    $authOk = ($LASTEXITCODE -eq 0)
    $ErrorActionPreference = $prevEap
    if (-not $authOk) {
        throw "gh is not authenticated. Run: gh auth login"
    }

    $latestJson = Get-NativeOutput "gh" @("release", "view", "-R", "SensorsINI/jaer", "--json", "tagName,isDraft,isPrerelease,publishedAt")
    $latest = $latestJson | ConvertFrom-Json
    if ($latest.isDraft -or $latest.isPrerelease) {
        throw "GitHub Latest is not a public release"
    }
    if ($latest.tagName -ne $ver) {
        throw "VERSION/tag $ver is not GitHub Latest ($($latest.tagName)). Hash the public Latest exe."
    }

    $relJson = Get-NativeOutput "gh" @("release", "view", $ver, "-R", "SensorsINI/jaer", "--json", "tagName,isDraft,isPrerelease,publishedAt")
    $rel = $relJson | ConvertFrom-Json
    if ($rel.isDraft -or $rel.isPrerelease) {
        throw "Release $ver is still a draft or prerelease"
    }
    $published = [string]$rel.publishedAt
    if ($published.Length -lt 10) {
        throw "Release $ver has no publishedAt date"
    }
    return $published.Substring(0, 10)
}

function Update-Manifests {
    param(
        [string]$ver,
        [string]$prev,
        [string]$releaseDate
    )

    $us = $ver -replace '\.', '_'
    $file = "jAER_windows-x64_{0}.exe" -f $us
    $url = "https://github.com/SensorsINI/jaer/releases/download/{0}/{1}" -f $ver, $file
    $notes = "https://github.com/SensorsINI/jaer/releases/tag/{0}" -f $ver
    $prevDir = Join-Path $root "packaging\winget\$prev"
    $dst = Join-Path $root "packaging\winget\$ver"
    $downloadDir = Join-Path $env:TEMP "jaer-$ver"
    $exePath = Join-Path $downloadDir $file

    if (-not (Test-Path -LiteralPath $prevDir)) {
        throw "Previous manifests missing: $prevDir"
    }

    Write-Host "Downloading $file from release $ver"
    if (-not $WhatIf) {
        New-Item -ItemType Directory -Path $downloadDir -Force | Out-Null
        Invoke-Native "gh" @("release", "download", $ver, "-R", "SensorsINI/jaer", "-D", $downloadDir, "--clobber", "-p", $file)
        if (-not (Test-Path -LiteralPath $exePath)) {
            throw "Download did not produce $exePath"
        }
        $secModule = Join-Path $PSHOME "Modules\Microsoft.PowerShell.Security\Microsoft.PowerShell.Security.psd1"
        if (Test-Path -LiteralPath $secModule) {
            Import-Module $secModule -ErrorAction Stop
        }
        $sig = Get-AuthenticodeSignature -FilePath $exePath
        if ($sig.Status -ne "Valid") {
            throw "Authenticode status is $($sig.Status), expected Valid"
        }
        $signer = [string]$sig.SignerCertificate.Subject
        if ($signer -notmatch "Tobias Delbruck") {
            throw "Exe signer is '$signer', expected Tobias Delbruck"
        }
        $sha = [System.Security.Cryptography.SHA256]::Create()
        $stream = [System.IO.File]::OpenRead($exePath)
        try {
            $hashBytes = $sha.ComputeHash($stream)
        } finally {
            $stream.Dispose()
            $sha.Dispose()
        }
        $hash = ([BitConverter]::ToString($hashBytes) -replace '-', '').ToLower()
    } else {
        $hash = "(whatif)"
    }

    Write-Host "InstallerUrl $url"
    Write-Host "InstallerSha256 $hash"
    Write-Host "ReleaseDate $releaseDate"
    Write-Host "Previous manifests $prev"

    if ($WhatIf) {
        Write-Host "WhatIf: would write $dst"
        return
    }

    New-Item -ItemType Directory -Path $dst -Force | Out-Null
    Copy-Item -Path (Join-Path $prevDir "*") -Destination $dst -Force

    $versionYaml = Join-Path $dst "SensorsINI.jAER.yaml"
    $installerYaml = Join-Path $dst "SensorsINI.jAER.installer.yaml"
    $localeYaml = Join-Path $dst "SensorsINI.jAER.locale.en-US.yaml"

    Set-YamlField $versionYaml '(?m)^PackageVersion:\s*.*$' "PackageVersion: $ver"
    Set-YamlField $installerYaml '(?m)^PackageVersion:\s*.*$' "PackageVersion: $ver"
    Set-YamlField $installerYaml '(?m)^ReleaseDate:\s*.*$' "ReleaseDate: $releaseDate"
    Set-YamlField $installerYaml '(?m)^(\s*)InstallerUrl:\s*.*$' "`${1}InstallerUrl: $url"
    Set-YamlField $installerYaml '(?m)^(\s*)InstallerSha256:\s*.*$' "`${1}InstallerSha256: $hash"
    Set-YamlField $installerYaml '(?m)^# SHA256 is Get-FileHash of the public .*$' "# SHA256 is Get-FileHash of the public $ver GitHub asset (not an rc)."
    Set-YamlField $localeYaml '(?m)^PackageVersion:\s*.*$' "PackageVersion: $ver"
    Set-YamlField $localeYaml '(?m)^ReleaseNotesUrl:\s*.*$' "ReleaseNotesUrl: $notes"

    foreach ($yaml in @($versionYaml, $installerYaml, $localeYaml)) {
        $text = Get-Content -LiteralPath $yaml -Raw
        if ($text -notmatch '(?m)^ManifestVersion:\s*1\.28\.0\s*$') {
            throw "$yaml is not ManifestVersion 1.28.0"
        }
        if ($text -notmatch [regex]::Escape("PackageVersion: $ver")) {
            throw "$yaml does not have PackageVersion $ver"
        }
    }

    Write-Host "Validating $dst"
    Invoke-Native "winget" @("validate", "--manifest", $dst)
    Write-Host "Wrote packaging\winget\$ver"
    Write-Host "Review those YAML files, then commit them in this jAER repo when you want."
}

function Submit-WingetPr {
    param(
        [string]$ver,
        [string]$pkgs
    )

    $src = Join-Path $root "packaging\winget\$ver"
    if (-not (Test-Path -LiteralPath (Join-Path $src "SensorsINI.jAER.installer.yaml"))) {
        throw "Manifests missing: $src. Run ant winget-manifests first."
    }

    $branch = "SensorsINI.jAER-$ver"
    $dest = Join-Path $pkgs "manifests\s\SensorsINI\jAER\$ver"

    Push-Location $pkgs
    try {
        $remoteNames = @(git remote)
        if ($LASTEXITCODE -ne 0) {
            throw "git remote failed with exit code $LASTEXITCODE"
        }
        if ($remoteNames -notcontains "upstream") {
            Write-Host "Adding upstream https://github.com/microsoft/winget-pkgs.git"
            if (-not $WhatIf) {
                Invoke-Native "git" @("remote", "add", "upstream", "https://github.com/microsoft/winget-pkgs.git")
            }
        } else {
            Write-Host "upstream remote already present"
        }

        $open = Get-NativeOutput "gh" @("pr", "list", "--repo", "microsoft/winget-pkgs", "--author", "@me", "--state", "open", "--search", "SensorsINI.jAER", "--json", "number,title,url")
        $parsed = $open | ConvertFrom-Json
        $openPrs = @()
        if ($null -ne $parsed) {
            $openPrs = @($parsed | Where-Object { $_.url })
        }
        if ($openPrs.Count -gt 0) {
            $first = $openPrs[0]
            $msg = "An open winget-pkgs PR already exists: $($first.url) ($($first.title)). One open PR for this package."
            if ($WhatIf) {
                Write-Host $msg
            } else {
                throw $msg
            }
        }

        Write-Host "Fork clone $pkgs"
        Write-Host "Branch $branch"
        if ($WhatIf) {
            Write-Host "WhatIf: would copy $src to $dest, push, and open a draft catalog PR"
            return
        }

        Invoke-Native "git" @("sparse-checkout", "set", "manifests/s/SensorsINI")
        Write-Host "Fetching upstream master"
        Invoke-Native "git" @("fetch", "--quiet", "upstream", "master")

        $existing = git branch --list $branch
        if ($existing) {
            throw "Branch $branch already exists in $pkgs. Delete it or finish that PR first."
        }
        $remoteBranch = git ls-remote --heads origin $branch
        if ($remoteBranch) {
            throw "Remote branch $branch already exists on origin."
        }

        Invoke-Native "git" @("switch", "--quiet", "-c", $branch, "upstream/master")
        New-Item -ItemType Directory -Path $dest -Force | Out-Null
        $utf8 = New-Object System.Text.UTF8Encoding $false
        Get-ChildItem -LiteralPath $src -File | ForEach-Object {
            $text = [System.IO.File]::ReadAllText($_.FullName) -replace "`r`n", "`n"
            [System.IO.File]::WriteAllText((Join-Path $dest $_.Name), $text, $utf8)
        }
        Invoke-Native "git" @("add", "--", "manifests/s/SensorsINI/jAER/$ver")
        Invoke-Native "git" @("commit", "-m", "Update SensorsINI.jAER to $ver.")
        Invoke-Native "git" @("push", "-u", "origin", "HEAD")
        Invoke-Native "gh" @(
            "pr", "create",
            "--draft",
            "--repo", "microsoft/winget-pkgs",
            "--title", "Update: SensorsINI.jAER to $ver",
            "--body", "Update SensorsINI.jAER to $ver from the public GitHub release exe. ManifestVersion 1.28.0. Validated with winget validate --manifest."
        )
        Write-Host "Draft PR opened. Review it, then mark it ready for review on GitHub."
    } finally {
        Pop-Location
    }
}

if ($Version -eq "") {
    $Version = Get-RepoVersion
}
if ($Version -notmatch '^\d+\.\d+\.\d+$') {
    throw "Version must be a public N.N.N tag, not '$Version'"
}
if ($Prev -eq "") {
    $Prev = Get-PreviousVersion $Version
}

Write-Host "winget $Action for jAER $Version (prev $Prev)"

if ($Action -eq "Manifests" -or $Action -eq "All") {
    $releaseDate = Assert-PublicLatest $Version
    Update-Manifests -ver $Version -prev $Prev -releaseDate $releaseDate
}

if ($Action -eq "Pr" -or $Action -eq "All") {
    if ($Action -eq "Pr") {
        $null = Assert-PublicLatest $Version
    }
    $pkgs = Find-PkgsDir $PkgsDir
    Submit-WingetPr -ver $Version -pkgs $pkgs
}
