# Hash the public Latest macOS DMGs, write packaging/homebrew/Casks/jaer.rb,
# and optionally open a draft PR on the SensorsINI/homebrew-jaer tap.
# Mark that draft ready on GitHub after you review it.
# brew audit / brew upgrade still need a Mac.
#
# Usage (repo root, Windows PowerShell 5.1):
#   powershell -File scripts/update-homebrew.ps1
#   powershell -File scripts/update-homebrew.ps1 -Action Cask
#   powershell -File scripts/update-homebrew.ps1 -Action Pr
#   powershell -File scripts/update-homebrew.ps1 -Action All
#   powershell -File scripts/update-homebrew.ps1 -WhatIf
#
# Version defaults to VERSION.txt. That tag must be GitHub Latest.
# Tap clone: -TapDir, then env HOMEBREW_JAER, then %USERPROFILE%\homebrew-jaer.

param(
    [ValidateSet("Cask", "Pr", "All")]
    [string]$Action = "Cask",
    [string]$Version = "",
    [string]$TapDir = "",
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

function Get-FileSha256([string]$path) {
    $sha = [System.Security.Cryptography.SHA256]::Create()
    $stream = [System.IO.File]::OpenRead($path)
    try {
        $hashBytes = $sha.ComputeHash($stream)
    } finally {
        $stream.Dispose()
        $sha.Dispose()
    }
    return ([BitConverter]::ToString($hashBytes) -replace '-', '').ToLower()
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
        throw "VERSION/tag $ver is not GitHub Latest ($($latest.tagName)). Hash the public Latest DMGs."
    }

    $relJson = Get-NativeOutput "gh" @("release", "view", $ver, "-R", "SensorsINI/jaer", "--json", "tagName,isDraft,isPrerelease,assets")
    $rel = $relJson | ConvertFrom-Json
    if ($rel.isDraft -or $rel.isPrerelease) {
        throw "Release $ver is still a draft or prerelease"
    }
    $names = @($rel.assets | ForEach-Object { $_.name })
    $us = $ver -replace '\.', '_'
    $arm = "jAER_macos_aarch64_{0}.dmg" -f $us
    $intel = "jAER_macos_{0}.dmg" -f $us
    if ($names -notcontains $arm) {
        throw "Release $ver is missing $arm"
    }
    if ($names -notcontains $intel) {
        throw "Release $ver is missing $intel"
    }
}

function Update-Cask {
    param([string]$ver)

    $us = $ver -replace '\.', '_'
    $armFile = "jAER_macos_aarch64_{0}.dmg" -f $us
    $intelFile = "jAER_macos_{0}.dmg" -f $us
    $cask = Join-Path $root "packaging\homebrew\Casks\jaer.rb"
    $downloadDir = Join-Path $env:TEMP "jaer-$ver"
    $armPath = Join-Path $downloadDir $armFile
    $intelPath = Join-Path $downloadDir $intelFile

    if (-not (Test-Path -LiteralPath $cask)) {
        throw "Cask missing: $cask"
    }

    Write-Host "Downloading $armFile and $intelFile from release $ver"
    if (-not $WhatIf) {
        New-Item -ItemType Directory -Path $downloadDir -Force | Out-Null
        Invoke-Native "gh" @("release", "download", $ver, "-R", "SensorsINI/jaer", "-D", $downloadDir, "--clobber", "-p", $armFile, "-p", $intelFile)
        if (-not (Test-Path -LiteralPath $armPath)) {
            throw "Download did not produce $armPath"
        }
        if (-not (Test-Path -LiteralPath $intelPath)) {
            throw "Download did not produce $intelPath"
        }
        $armHash = Get-FileSha256 $armPath
        $intelHash = Get-FileSha256 $intelPath
    } else {
        $armHash = "(whatif)"
        $intelHash = "(whatif)"
    }

    Write-Host "on_arm   $armFile"
    Write-Host "sha256   $armHash"
    Write-Host "on_intel $intelFile"
    Write-Host "sha256   $intelHash"

    if ($WhatIf) {
        Write-Host "WhatIf: would write $cask"
        return
    }

    $text = [System.IO.File]::ReadAllText($cask)
    $text = [regex]::Replace($text, '(?m)^  version ".*"$', "  version `"$ver`"")
    $text = [regex]::Replace($text, '(?m)^  # SHA256 of the public .* DMGs \(not an rc\)\. Installer \.app on the$', "  # SHA256 of the public $ver DMGs (not an rc). Installer .app on the")
    $text = [regex]::Replace($text, '(?m)^  # Apple Silicon DMG is "jAER .* Installer\.app"\.$', "  # Apple Silicon DMG is `"jAER $ver Installer.app`".")
    $armPattern = '(?s)(on_arm do\s+sha256 ")[0-9a-fA-F]{64}(")'
    $intelPattern = '(?s)(on_intel do\s+sha256 ")[0-9a-fA-F]{64}(")'
    if ($text -notmatch $armPattern) {
        throw "Did not find on_arm sha256 in $cask"
    }
    if ($text -notmatch $intelPattern) {
        throw "Did not find on_intel sha256 in $cask"
    }
    $text = [regex]::Replace($text, $armPattern, "`${1}$armHash`${2}")
    $text = [regex]::Replace($text, $intelPattern, "`${1}$intelHash`${2}")
    if ($text -notmatch [regex]::Escape("version `"$ver`"")) {
        throw "Cask does not have version $ver"
    }
    if ($text -notmatch [regex]::Escape("sha256 `"$armHash`"")) {
        throw "Cask does not have the Apple Silicon hash"
    }
    if ($text -notmatch [regex]::Escape("sha256 `"$intelHash`"")) {
        throw "Cask does not have the Intel hash"
    }
    $utf8 = New-Object System.Text.UTF8Encoding $false
    $text = $text -replace "`r`n", "`n"
    [System.IO.File]::WriteAllText($cask, $text, $utf8)
    Write-Host "Wrote packaging\homebrew\Casks\jaer.rb"
    Write-Host "Review that file, then commit it in this jAER repo when you want."
}

function Find-TapDir([string]$explicit) {
    $candidates = @()
    if ($explicit) { $candidates += $explicit }
    if ($env:HOMEBREW_JAER) { $candidates += $env:HOMEBREW_JAER }
    $candidates += (Join-Path $env:USERPROFILE "homebrew-jaer")
    foreach ($dir in $candidates) {
        if ($dir -and (Test-Path -LiteralPath (Join-Path $dir ".git"))) {
            return (Resolve-Path -LiteralPath $dir).Path
        }
    }
    $dest = Join-Path $env:USERPROFILE "homebrew-jaer"
    if ($WhatIf) {
        Write-Host "WhatIf: would clone https://github.com/SensorsINI/homebrew-jaer.git to $dest"
        return $dest
    }
    Write-Host "Cloning https://github.com/SensorsINI/homebrew-jaer.git to $dest"
    Invoke-Native "git" @("clone", "https://github.com/SensorsINI/homebrew-jaer.git", $dest)
    return (Resolve-Path -LiteralPath $dest).Path
}

function Submit-HomebrewPr {
    param(
        [string]$ver,
        [string]$tap
    )

    $src = Join-Path $root "packaging\homebrew\Casks\jaer.rb"
    if (-not (Test-Path -LiteralPath $src)) {
        throw "Cask missing: $src. Run ant homebrew-cask first."
    }
    $caskText = [System.IO.File]::ReadAllText($src)
    if ($caskText -notmatch [regex]::Escape("version `"$ver`"")) {
        throw "Cask is not version $ver. Run ant homebrew-cask first."
    }

    $branch = "jaer-$ver"
    $dest = Join-Path $tap "Casks\jaer.rb"

    $open = Get-NativeOutput "gh" @("pr", "list", "--repo", "SensorsINI/homebrew-jaer", "--author", "@me", "--state", "open", "--json", "number,title,url")
    $parsed = $open | ConvertFrom-Json
    $openPrs = @()
    if ($null -ne $parsed) {
        $openPrs = @($parsed | Where-Object { $_.url })
    }
    if ($openPrs.Count -gt 0) {
        $first = $openPrs[0]
        $msg = "An open homebrew-jaer PR already exists: $($first.url) ($($first.title)). One open PR for this tap."
        if ($WhatIf) {
            Write-Host $msg
        } else {
            throw $msg
        }
    }

    Write-Host "Tap clone $tap"
    Write-Host "Branch $branch"
    if ($WhatIf) {
        Write-Host "WhatIf: would copy $src to $dest, push, and open a draft tap PR"
        return
    }

    Push-Location $tap
    try {
        Invoke-Native "git" @("fetch", "--quiet", "origin")
        Invoke-Native "git" @("switch", "--quiet", "main")
        Invoke-Native "git" @("pull", "--quiet", "--ff-only", "origin", "main")

        $existing = git branch --list $branch
        if ($existing) {
            throw "Branch $branch already exists in $tap. Delete it or finish that PR first."
        }
        $remoteBranch = git ls-remote --heads origin $branch
        if ($remoteBranch) {
            throw "Remote branch $branch already exists on origin."
        }

        Invoke-Native "git" @("switch", "--quiet", "-c", $branch)
        $utf8 = New-Object System.Text.UTF8Encoding $false
        $text = [System.IO.File]::ReadAllText($src) -replace "`r`n", "`n"
        [System.IO.File]::WriteAllText($dest, $text, $utf8)
        Invoke-Native "git" @("add", "--", "Casks/jaer.rb")
        Invoke-Native "git" @("commit", "-m", "Update jAER cask to $ver.")
        Invoke-Native "git" @("push", "-u", "origin", "HEAD")
        Invoke-Native "gh" @(
            "pr", "create",
            "--draft",
            "--repo", "SensorsINI/homebrew-jaer",
            "--title", "Update jAER cask to $ver",
            "--body", "Update the jAER cask to $ver from the public GitHub release DMGs. SHA256 values are of those public-tag files, not an rc."
        )
        Write-Host "Draft PR opened. Review it, then mark it ready for review on GitHub."
        Write-Host "brew audit and brew upgrade still need a Mac."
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

Write-Host "homebrew $Action for jAER $Version"

if ($Action -eq "Cask" -or $Action -eq "All") {
    Assert-PublicLatest $Version
    Update-Cask -ver $Version
}

if ($Action -eq "Pr" -or $Action -eq "All") {
    if ($Action -eq "Pr") {
        $null = Assert-PublicLatest $Version
    }
    $tap = Find-TapDir $TapDir
    Submit-HomebrewPr -ver $Version -tap $tap
}
