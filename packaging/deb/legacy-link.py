#!/usr/bin/python3 -I
"""Invoked explicitly through polkit. Move only a verified, root-owned symlink."""
import os
import stat
import sys
from pathlib import Path


def move(action, expected, directory=Path("/usr/local/bin")):
    if action not in ("park", "restore") or not expected.is_absolute() or expected.name != "jaer":
        raise ValueError("Unexpected operation or launcher")
    for folder in (directory, *directory.parents):
        st = folder.lstat()
        if not stat.S_ISDIR(st.st_mode) or st.st_uid != 0 or st.st_mode & 0o022:
            raise PermissionError(f"Not a root-controlled directory: {folder}")
    src = directory / "jaer"
    dst = directory / "jaer.before-deb"
    if action == "restore":
        src, dst = dst, src
    info = src.lstat()
    if not stat.S_ISLNK(info.st_mode) or info.st_uid != 0 or src.readlink() != expected:
        raise ValueError("The system link changed. No action taken.")
    # Never follow a symlink into the user's home and never clobber another link.
    os.link(src, dst, follow_symlinks=False)
    src.unlink()


if __name__ == "__main__":
    if len(sys.argv) != 3 or os.geteuid() != 0:
        sys.exit("Use jaer-migrate --apply --system-link as your normal user.")
    move(sys.argv[1], Path(sys.argv[2]))
