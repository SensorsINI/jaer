#!/usr/bin/env python3
"""Render the release body from a template without modifying the source notes."""

import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import tempfile

TOKEN = "{{JAER_DEB_SHA256}}"


def checksum(path):
    digest = hashlib.sha256()
    with path.open("rb") as src:
        for chunk in iter(lambda: src.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def uploaded_checksum(tag, name):
    # Match gh release edit's current repo and tag, including a draft or RC.
    metadata = subprocess.check_output(
        ["gh", "release", "view", tag, "--json", "assets"])
    matches = [a for a in json.loads(metadata)["assets"] if a["name"] == name]
    if len(matches) != 1 or matches[0].get("state") != "uploaded":
        raise ValueError(f"Expected one uploaded {name} on release {tag}")
    digest = matches[0].get("digest")
    if digest:
        if not re.fullmatch(r"sha256:[0-9a-fA-F]{64}", digest):
            raise ValueError(f"Invalid SHA-256 for {name}")
        return digest[7:].lower()

    # Older gh versions and some assets lack a digest. Never use a local rebuild.
    with tempfile.TemporaryDirectory() as directory:
        subprocess.run(["gh", "release", "download", tag, "--pattern", name,
                        "--dir", directory], check=True)
        return checksum(Path(directory) / name)


def render(notes, tag, dist=None, preview=False):
    if TOKEN not in notes:
        if "Unsigned · SHA-256<br>" in notes:
            raise ValueError(f"Keep {TOKEN} in the .deb row instead of a fixed digest")
        return notes  # Earlier releases have no template fields.
    if not re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+(?:-rc\.[0-9]+)?", tag):
        raise ValueError(f"Invalid release tag {tag}")
    version = tag.split("-rc.")[0]
    name = "jAER_linux-amd64_" + version.replace(".", "_") + ".deb"
    if notes.count(TOKEN) != 1 or f"/releases/download/{version}/{name}" not in notes:
        raise ValueError(f"Expected one {TOKEN} and a download link for {name}")
    if preview:
        digest = "pending build"
    elif dist is not None:
        digest = checksum(dist / name)
    else:
        digest = uploaded_checksum(tag, name)
    # RCs share the stable installer names and source notes, but have their own assets.
    return notes.replace(TOKEN, digest).replace(
        f"/releases/download/{version}/", f"/releases/download/{tag}/")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--tag", required=True)
    parser.add_argument("--notes", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--dist", type=Path, help="Use assembled installers before upload")
    mode.add_argument("--preview", action="store_true", help="Offline preview without a checksum")
    args = parser.parse_args()
    if args.notes.resolve() == args.output.resolve():
        parser.error("Use a separate file for the rendered release body")
    try:
        body = render(args.notes.read_text(encoding="utf-8"), args.tag, args.dist, args.preview)
        args.output.write_bytes(body.encode("utf-8"))
    except (ValueError, OSError, subprocess.CalledProcessError) as error:
        parser.error(str(error))


if __name__ == "__main__":
    main()
