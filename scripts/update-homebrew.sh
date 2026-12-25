#!/usr/bin/env bash
# Hash the public Latest macOS DMGs, write packaging/homebrew/Casks/jaer.rb,
# and optionally open a draft PR on the SensorsINI/homebrew-jaer tap.
# Mark that draft ready on GitHub after you review it.
# brew audit / brew upgrade still need a Mac.
#
# Usage (repo root):
#   bash scripts/update-homebrew.sh
#   bash scripts/update-homebrew.sh --action cask
#   bash scripts/update-homebrew.sh --action pr
#   bash scripts/update-homebrew.sh --action all
#   bash scripts/update-homebrew.sh --whatif
#
# Version defaults to VERSION.txt. That tag must be GitHub Latest.
# Tap clone: --tap-dir, then HOMEBREW_JAER, then $HOME/homebrew-jaer.

set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

ACTION="cask"
VERSION=""
TAP_DIR=""
WHATIF=0

while [[ $# -gt 0 ]]; do
  case "$1" in
    --action) ACTION="$2"; shift 2 ;;
    --version) VERSION="$2"; shift 2 ;;
    --tap-dir) TAP_DIR="$2"; shift 2 ;;
    --whatif) WHATIF=1; shift ;;
    *) echo "Unknown argument: $1" >&2; exit 1 ;;
  esac
done

case "$ACTION" in
  cask|Cask) ACTION="cask" ;;
  pr|Pr) ACTION="pr" ;;
  all|All) ACTION="all" ;;
  *) echo "Action must be cask, pr, or all" >&2; exit 1 ;;
esac

if [[ -z "$VERSION" ]]; then
  VERSION="$(tr -d '[:space:]' < VERSION.txt)"
fi
if [[ ! "$VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
  echo "Version must be a public N.N.N tag, not '$VERSION'" >&2
  exit 1
fi

assert_public_latest() {
  local ver="$1"
  if ! gh auth status >/dev/null 2>&1; then
    echo "gh is not authenticated. Run: gh auth login" >&2
    exit 1
  fi
  local latest draft pre tag
  latest="$(gh release view -R SensorsINI/jaer --json tagName,isDraft,isPrerelease)"
  tag="$(python3 -c 'import json,sys; d=json.load(sys.stdin); print(d["tagName"])' <<<"$latest")"
  draft="$(python3 -c 'import json,sys; d=json.load(sys.stdin); print(d["isDraft"])' <<<"$latest")"
  pre="$(python3 -c 'import json,sys; d=json.load(sys.stdin); print(d["isPrerelease"])' <<<"$latest")"
  if [[ "$draft" == "True" || "$pre" == "True" ]]; then
    echo "GitHub Latest is not a public release" >&2
    exit 1
  fi
  if [[ "$tag" != "$ver" ]]; then
    echo "VERSION/tag $ver is not GitHub Latest ($tag). Hash the public Latest DMGs." >&2
    exit 1
  fi
  local us="${ver//./_}"
  local assets
  assets="$(gh release view "$ver" -R SensorsINI/jaer --json assets --jq '.assets[].name')"
  grep -qx "jAER_macos_aarch64_${us}.dmg" <<<"$assets" || { echo "Release $ver is missing jAER_macos_aarch64_${us}.dmg" >&2; exit 1; }
  grep -qx "jAER_macos_${us}.dmg" <<<"$assets" || { echo "Release $ver is missing jAER_macos_${us}.dmg" >&2; exit 1; }
}

update_cask() {
  local ver="$1"
  local us="${ver//./_}"
  local arm="jAER_macos_aarch64_${us}.dmg"
  local intel="jAER_macos_${us}.dmg"
  local cask="$ROOT/packaging/homebrew/Casks/jaer.rb"
  local dir="${TMPDIR:-/tmp}/jaer-$ver"
  local arm_hash intel_hash

  echo "Downloading $arm and $intel from release $ver"
  if [[ "$WHATIF" -eq 0 ]]; then
    mkdir -p "$dir"
    gh release download "$ver" -R SensorsINI/jaer -D "$dir" --clobber -p "$arm" -p "$intel"
    arm_hash="$(shasum -a 256 "$dir/$arm" | awk '{print $1}')"
    intel_hash="$(shasum -a 256 "$dir/$intel" | awk '{print $1}')"
  else
    arm_hash="(whatif)"
    intel_hash="(whatif)"
  fi

  echo "on_arm   $arm"
  echo "sha256   $arm_hash"
  echo "on_intel $intel"
  echo "sha256   $intel_hash"

  if [[ "$WHATIF" -eq 1 ]]; then
    echo "WhatIf: would write $cask"
    return
  fi

  python3 - "$cask" "$ver" "$arm_hash" "$intel_hash" <<'PY'
import pathlib, re, sys
path, ver, arm, intel = sys.argv[1:]
text = pathlib.Path(path).read_text(encoding="utf-8")
text2, n = re.subn(r'(?m)^  version ".*"$', f'  version "{ver}"', text, count=1)
if n != 1:
    raise SystemExit("Did not find version in cask")
text2, n = re.subn(
    r'(?m)^  # SHA256 of the public .* DMGs \(not an rc\)\. Installer \.app on the$',
    f'  # SHA256 of the public {ver} DMGs (not an rc). Installer .app on the',
    text2, count=1)
if n != 1:
    raise SystemExit("Did not find SHA256 comment in cask")
text2, n = re.subn(
    r'(?m)^  # Apple Silicon DMG is "jAER .* Installer\.app"\.$',
    f'  # Apple Silicon DMG is "jAER {ver} Installer.app".',
    text2, count=1)
if n != 1:
    raise SystemExit("Did not find installer app comment in cask")
text2, n = re.subn(r'(on_arm do\s+sha256 ")[0-9a-fA-F]{64}(")', rf'\g<1>{arm}\2', text2, count=1, flags=re.S)
if n != 1:
    raise SystemExit("Did not find on_arm sha256 in cask")
text2, n = re.subn(r'(on_intel do\s+sha256 ")[0-9a-fA-F]{64}(")', rf'\g<1>{intel}\2', text2, count=1, flags=re.S)
if n != 1:
    raise SystemExit("Did not find on_intel sha256 in cask")
pathlib.Path(path).write_text(text2.replace("\r\n", "\n"), encoding="utf-8")
PY
  echo "Wrote packaging/homebrew/Casks/jaer.rb"
  echo "Review that file, then commit it in this jAER repo when you want."
}

find_tap_dir() {
  local candidates=()
  [[ -n "$TAP_DIR" ]] && candidates+=("$TAP_DIR")
  [[ -n "${HOMEBREW_JAER:-}" ]] && candidates+=("$HOMEBREW_JAER")
  candidates+=("$HOME/homebrew-jaer")
  local dir
  for dir in "${candidates[@]}"; do
    if [[ -d "$dir/.git" ]]; then
      echo "$dir"
      return
    fi
  done
  local dest="$HOME/homebrew-jaer"
  if [[ "$WHATIF" -eq 1 ]]; then
    echo "WhatIf: would clone https://github.com/SensorsINI/homebrew-jaer.git to $dest" >&2
    echo "$dest"
    return
  fi
  echo "Cloning https://github.com/SensorsINI/homebrew-jaer.git to $dest" >&2
  git clone https://github.com/SensorsINI/homebrew-jaer.git "$dest"
  echo "$dest"
}

submit_pr() {
  local ver="$1"
  local tap="$2"
  local src="$ROOT/packaging/homebrew/Casks/jaer.rb"
  local branch="jaer-$ver"
  if ! grep -q "version \"$ver\"" "$src"; then
    echo "Cask is not version $ver. Run ant homebrew-cask first." >&2
    exit 1
  fi

  local open
  open="$(gh pr list --repo SensorsINI/homebrew-jaer --author "@me" --state open --json number,title,url)"
  if [[ "$open" != "[]" ]]; then
    local url title
    url="$(python3 -c 'import json,sys; d=json.load(sys.stdin); print(d[0]["url"] if d else "")' <<<"$open")"
    title="$(python3 -c 'import json,sys; d=json.load(sys.stdin); print(d[0]["title"] if d else "")' <<<"$open")"
    if [[ -n "$url" ]]; then
      local msg="An open homebrew-jaer PR already exists: $url ($title). One open PR for this tap."
      if [[ "$WHATIF" -eq 1 ]]; then
        echo "$msg"
      else
        echo "$msg" >&2
        exit 1
      fi
    fi
  fi

  echo "Tap clone $tap"
  echo "Branch $branch"
  if [[ "$WHATIF" -eq 1 ]]; then
    echo "WhatIf: would copy $src to $tap/Casks/jaer.rb, push, and open a draft tap PR"
    return
  fi

  (
    cd "$tap"
    git fetch --quiet origin
    git switch --quiet main
    git pull --quiet --ff-only origin main
    if git branch --list "$branch" | grep -q .; then
      echo "Branch $branch already exists in $tap. Delete it or finish that PR first." >&2
      exit 1
    fi
    if git ls-remote --heads origin "$branch" | grep -q .; then
      echo "Remote branch $branch already exists on origin." >&2
      exit 1
    fi
    git switch --quiet -c "$branch"
    cp "$src" Casks/jaer.rb
    git add -- Casks/jaer.rb
    git commit -m "Update jAER cask to $ver."
    git push -u origin HEAD
    gh pr create --draft --repo SensorsINI/homebrew-jaer \
      --title "Update jAER cask to $ver" \
      --body "Update the jAER cask to $ver from the public GitHub release DMGs. SHA256 values are of those public-tag files, not an rc."
  )
  echo "Draft PR opened. Review it, then mark it ready for review on GitHub."
  echo "brew audit and brew upgrade still need a Mac."
}

echo "homebrew $ACTION for jAER $VERSION"

if [[ "$ACTION" == "cask" || "$ACTION" == "all" ]]; then
  assert_public_latest "$VERSION"
  update_cask "$VERSION"
fi

if [[ "$ACTION" == "pr" || "$ACTION" == "all" ]]; then
  if [[ "$ACTION" == "pr" ]]; then
    assert_public_latest "$VERSION"
  fi
  TAP="$(find_tap_dir)"
  submit_pr "$VERSION" "$TAP"
fi
