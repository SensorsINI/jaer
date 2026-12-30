#!/usr/bin/python3 -I
"""Reversible, per-user migration of install4j shortcuts. Never run as root."""
import argparse
import fcntl
import json
import os
from pathlib import Path
import re
import shlex
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET

APP_ID = "9973-7238-2132-7351"
NEW_ID = "jaer.desktop"
MASK = "[Desktop Entry]\nType=Application\nName=jAER (previous installer)\nHidden=true\n"
LINK_TOOL = "/usr/lib/jaer/legacy-link"


def installation(root, media):
    try:
        general = ET.parse(root / ".install4j/i4jparams.conf").find("general")
        if (general is not None and general.get("applicationId") == APP_ID
                and general.get("mediaSetId") == media and (root / "jaer").is_file()
                and os.access(root / "jaer", os.X_OK)):
            return general.get("applicationVersion")
    except (OSError, ET.ParseError):
        pass
    return None


def desktop_target(file):
    try:
        inside = False
        for line in file.read_text().splitlines():
            if line.startswith("["):
                inside = line == "[Desktop Entry]"
            if inside and line.startswith("Exec="):
                return Path(shlex.split(line[5:])[0])
    except (OSError, ValueError, IndexError):
        pass
    return None


def atomic_write(path, text):
    path.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(mode="w", dir=path.parent, delete=False) as f:
        try:
            f.write(text)
            f.flush()
            os.fsync(f.fileno())
            f.close()
            os.replace(f.name, path)
        finally:
            Path(f.name).unlink(missing_ok=True)


def preferences():
    if "GNOME" not in os.getenv("XDG_CURRENT_DESKTOP", ""):
        return None
    try:
        from gi.repository import Gio
        schemas = Gio.SettingsSchemaSource.get_default()
        if schemas and schemas.lookup("org.gnome.shell", True):
            return Gio.Settings.new("org.gnome.shell")
    except ImportError:
        pass
    return None


def set_pins(settings, pins):
    if not settings.set_strv("favorite-apps", pins):
        raise RuntimeError("GNOME favorites are read-only")
    settings.sync()
    if list(settings.get_strv("favorite-apps")) != pins:
        raise RuntimeError("GNOME did not save the pinned launcher")


def admin(action, target):
    # Explicit polkit request, never called from dpkg or on automatic startup.
    subprocess.run(["/usr/bin/pkexec", LINK_TOOL, action, str(target)], check=True)


class Migration:
    def __init__(self, home, system, user_apps, state, settings, authorize=admin):
        self.home, self.apps, self.state = home, user_apps, state
        self.settings, self.authorize = settings, authorize
        self.dest = system / "opt/jAER"
        self.link = system / "usr/local/bin/jaer"
        self.backup = self.link.with_name("jaer.before-deb")
        self.journal = state / "migration.json"
        self.version = installation(self.dest, "45")
        self.legacy = {}
        self.entries = {}
        self.target = None
        self.cli = system / "usr/bin/jaer"
        candidates = {home / "jAER"}
        if self.link.is_symlink():
            candidates.add(self.link.resolve().parent)
        for folder in (system / "usr/share/applications", system / "usr/local/share/applications", self.apps):
            for file in folder.glob("install4j_*-jaer.desktop"):
                exe = desktop_target(file)
                if exe and exe.is_absolute() and exe.name == "jaer":
                    candidates.add(exe.parent)
                self.entries[file.name] = exe
        for root in candidates:
            v = installation(root, "37")
            if v and root.resolve() != self.dest.resolve():
                self.legacy[root / "jaer"] = v
        self.entries = {name: exe for name, exe in self.entries.items() if exe in self.legacy}
        if self.link.is_symlink() and self.link.readlink() in self.legacy:
            self.target = self.link.readlink()
        self.pins = list(settings.get_strv("favorite-apps")) if settings else []

    def ready(self):
        marker = self.dest / ".jaer-packaged-install"
        return (self.version and self.cli.is_file() and marker.is_file()
                and marker.read_text().strip() == "deb")

    def summary(self):
        lines = [f"Debian jAER {self.version or 'not detected'}   {self.dest}"]
        lines += [f"Previous jAER {v}   {p.parent}" for p, v in self.legacy.items()]
        lines += [f"{name}" + (" (pinned)" if name in self.pins else "") for name in self.entries]
        if self.target:
            lines.append(f"{self.link} → {self.target}")
        elif os.path.lexists(self.link):
            lines.append(f"Unrecognized {self.link} will be left alone.")
        return "\n".join(lines)

    def save(self, record):
        atomic_write(self.journal, json.dumps(record, indent=2) + "\n")

    def migrate(self, hide=True, pin=True, path=False):
        if not self.ready() or not self.legacy:
            raise RuntimeError("Both verified installations are required")
        if self.journal.exists() and json.loads(self.journal.read_text())["decision"] != "keep":
            raise RuntimeError("A migration already exists. Run jaer-migrate --rollback first.")
        pinned = set(self.pins).intersection(self.entries)
        if hide and pinned and not pin:
            raise RuntimeError("Replace the old pin before hiding its launcher.")
        record = {"decision": "migrated", "files": {}}
        if hide:
            for name in self.entries:
                file = self.apps / name
                if file.is_symlink() or (file.exists() and desktop_target(file) != self.entries[name]):
                    raise RuntimeError(f"Will not overwrite {file}")
                record["files"][name] = file.read_text() if file.exists() else None
        if pin and pinned:
            new = []
            for item in self.pins:
                if item in pinned:
                    item = NEW_ID
                if item != NEW_ID or item not in new:
                    new.append(item)
            record.update(before=self.pins, after=new)
        if path and self.target:
            if os.path.lexists(self.backup):
                raise RuntimeError(f"Backup already exists at {self.backup}")
            record["target"] = str(self.target)
        self.save(record)
        try:
            for name in record["files"]:
                atomic_write(self.apps / name, MASK)
            if "before" in record:
                set_pins(self.settings, record["after"])
            if "target" in record:
                self.authorize("park", self.target)
        except Exception:
            self.rollback()
            raise

    def rollback(self):
        if not self.journal.exists():
            return
        rec = json.loads(self.journal.read_text())
        conflicts = []
        for name, original in rec.get("files", {}).items():
            if not re.fullmatch(r"install4j_[^/]+-jaer\.desktop", name):
                raise RuntimeError("Unexpected desktop ID in migration record")
            f = self.apps / name
            if f.is_symlink():
                conflicts.append(name)
                continue
            current = f.read_text() if f.exists() else None
            if current == original:
                continue
            if current != MASK:
                conflicts.append(name)
            elif original is None:
                f.unlink()
            else:
                atomic_write(f, original)
        if "before" in rec:
            pins = list(self.settings.get_strv("favorite-apps")) if self.settings else None
            if pins == rec["after"]:
                set_pins(self.settings, rec["before"])
            elif pins != rec["before"]:
                conflicts.append("GNOME favorites")
        if "target" in rec:
            target = Path(rec["target"])
            if self.backup.is_symlink() and self.backup.readlink() == target:
                self.authorize("restore", target)
            elif not self.link.is_symlink() or self.link.readlink() != target:
                conflicts.append(str(self.link))
        if conflicts:
            raise RuntimeError("Kept subsequent edits. Review " + ", ".join(conflicts))
        self.journal.unlink()


def dialog(m, from_legacy=False):
    import gi
    gi.require_version("Gtk", "3.0")
    from gi.repository import Gtk
    if not Gtk.init_check()[0]:
        return
    window = Gtk.Dialog(title="Switch to Debian jAER")
    window.add_buttons("Decide later", Gtk.ResponseType.CANCEL, "Keep both",
                       Gtk.ResponseType.NO, "Migrate", Gtk.ResponseType.YES)
    box = window.get_content_area()
    box.set_spacing(12)
    box.set_border_width(18)
    box.add(Gtk.Label(label=m.summary(), xalign=0, selectable=True))
    box.add(Gtk.Label(label="Keep your files, preferences and previous installation.\n"
                      "Run jaer-migrate --rollback before removing the Debian package to undo.", xalign=0))

    def option(text, available, checked):
        button = Gtk.CheckButton.new_with_label(text)
        button.set_sensitive(bool(available))
        button.set_active(bool(available and checked))
        box.add(button)
        return button

    hide = option("Hide previous menu entries for my account", m.entries, True)
    pin = option("Replace my pinned GNOME launcher", set(m.pins).intersection(m.entries), True)
    path = option("Switch /usr/local/bin/jaer for all users (administrator approval)", m.target, False)
    old = m.home / "jAER/uninstall"
    remove = option("Open the old installer’s uninstall wizard after switching",
                    not from_legacy and not m.target and old.is_file() and old.parent / "jaer" in m.legacy, False)
    if from_legacy:
        box.add(Gtk.Label(label="This window is running the older copy. Quit it and relaunch jAER after switching.", xalign=0))
    window.show_all()
    response = window.run()
    window.hide()
    try:
        if response == Gtk.ResponseType.NO:
            m.save({"decision": "keep"})
        if response == Gtk.ResponseType.YES:
            if remove.get_active() and m.target:
                raise RuntimeError("Keep the old installation while its system shortcut is in use. "
                                   "Retire it separately after verifying the migration.")
            m.migrate(hide.get_active(), pin.get_active(), path.get_active())
            message = "Launch the packaged copy with /usr/bin/jaer."
            if m.target and not path.get_active():
                message += "\nThe existing system command still points to the old version."
            if remove.get_active():
                subprocess.Popen([str(old)], cwd=old.parent)
            Gtk.MessageDialog(message_type=Gtk.MessageType.INFO, buttons=Gtk.ButtonsType.OK,
                              text=message).run()
    except (OSError, RuntimeError, subprocess.CalledProcessError) as exc:
        Gtk.MessageDialog(message_type=Gtk.MessageType.ERROR, buttons=Gtk.ButtonsType.OK,
                          text=str(exc)).run()
        raise
    finally:
        window.destroy()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    group = parser.add_mutually_exclusive_group()
    for name in ("dry-run", "gui", "auto", "apply", "keep-both", "rollback"):
        group.add_argument("--" + name, action="store_true")
    parser.add_argument("--system-link", action="store_true", help="with --apply, ask polkit to park the old system link")
    parser.add_argument("--from-legacy", action="store_true")
    opts = parser.parse_args()
    if os.geteuid() == 0:
        parser.error("Run as your normal desktop user, without sudo.")
    if opts.system_link and not opts.apply:
        parser.error("--system-link requires --apply")
    home = Path.home()
    state = Path(os.getenv("XDG_STATE_HOME") or home / ".local/state") / "jaer"
    apps = Path(os.getenv("XDG_DATA_HOME") or home / ".local/share") / "applications"
    if opts.auto and (state / "migration.json").exists():
        return
    m = Migration(home, Path("/"), apps, state, preferences())
    if not any((opts.gui, opts.auto, opts.apply, opts.keep_both, opts.rollback)):
        print(m.summary())
        return
    state.mkdir(parents=True, mode=0o700, exist_ok=True)
    with (state / "migration.lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        if opts.rollback:
            return m.rollback()
        if not m.ready() or not m.legacy:
            if opts.auto:
                return
            raise RuntimeError("No matching install4j and Debian pair was found.")
        if m.journal.exists():
            decision = json.loads(m.journal.read_text())["decision"]
            if opts.auto or decision != "keep":
                if not opts.auto:
                    print("Migration already recorded. Use --rollback to undo it.")
                return
        if opts.keep_both:
            m.save({"decision": "keep"})
        elif opts.apply:
            m.migrate(path=opts.system_link)
            print("Migration saved. Run jaer-migrate --rollback to undo.")
            if m.target and not opts.system_link:
                print("Old system link left in place. Use /usr/bin/jaer.")
        else:
            dialog(m, opts.from_legacy)


if __name__ == "__main__":
    try:
        main()
    except (OSError, ImportError, RuntimeError, ValueError, subprocess.CalledProcessError) as e:
        sys.exit(str(e))
