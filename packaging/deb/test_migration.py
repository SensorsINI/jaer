"""Run as a regular user. No changes to installed applications or session settings."""
import importlib.util
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
from unittest.mock import patch

HERE = Path(__file__).resolve().parent


def load(name):
    spec = importlib.util.spec_from_file_location(name, HERE / (name + ".py"))
    code = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(code)
    return code


migration = load("jaer-migrate")
link_tool = load("legacy-link")
OLD = "install4j_lltct8-jaer.desktop"


class Pins:
    def __init__(self):
        self.items = ["editor.desktop", OLD, "files.desktop"]

    def get_strv(self, key):
        return self.items

    def set_strv(self, key, items):
        self.items = list(items)
        return True

    def sync(self):
        pass


def file(path, text, executable=False):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text)
    if executable:
        path.chmod(0o755)


def app(folder, media):
    file(folder / "jaer", "#!/bin/sh\n", True)
    file(folder / ".install4j/i4jparams.conf",
         f'<config><general applicationId="{migration.APP_ID}" mediaSetId="{media}" applicationVersion="3.{media}"/></config>')


class TestApplicationJar(unittest.TestCase):
    def test_rejects_missing_or_duplicate_jar(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp) / "package"
            deb = Path(tmp) / "test.deb"
            file(root / "DEBIAN/control", "Package: jaer\nVersion: 3.10.0\nArchitecture: amd64\n"
                 "Maintainer: Test <test@example.invalid>\nDescription: test\n")
            dist = root / "opt/jAER/dist"
            for case in ("missing", "duplicate"):
                with self.subTest(case=case):
                    if case == "duplicate":
                        file(dist / "jAER.jar", "current")
                        file(dist / "jAER (conflicted copy).jar", "old")
                    subprocess.run(["dpkg-deb", "--build", root, deb], check=True, capture_output=True)
                    result = subprocess.run(["bash", HERE / "prepare.sh", deb], capture_output=True, text=True)
                    self.assertNotEqual(result.returncode, 0)
                    self.assertIn("Expected only dist/jAER.jar", result.stderr)


class TestMigration(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.home = self.root / "home/test user"
        self.old = self.home / "jAER"
        self.new = self.root / "opt/jAER"
        self.apps = self.home / ".local/share/applications"
        self.system_apps = self.root / "usr/share/applications"
        self.state = self.home / ".local/state/jaer"
        self.pins = Pins()
        app(self.old, 37)
        app(self.new, 45)
        file(self.new / ".jaer-packaged-install", "deb\n")
        file(self.root / "usr/bin/jaer", "#!/bin/sh\n", True)
        self.link = self.root / "usr/local/bin/jaer"
        self.link.parent.mkdir(parents=True)
        self.link.symlink_to(self.old / "jaer")
        self.text = f'[Desktop Entry]\nExec="{self.old}/jaer" %U\n'
        file(self.system_apps / OLD, self.text)

    def check(self, auth=None):
        def fake(action, target):
            with patch.object(Path, "lstat", guarded):
                link_tool.move(action, target, self.link.parent)
        original = Path.lstat

        def guarded(path):
            # Pretend the private temporary tree has root-owned system directories.
            st = list(original(path))
            st[4] = 0
            st[0] &= ~0o022
            return os.stat_result(st)
        return migration.Migration(self.home, self.root, self.apps, self.state, self.pins, auth or fake)

    def test_apply_and_undo(self):
        file(self.apps / OLD, self.text)
        m = self.check()
        self.assertTrue(m.ready())
        self.assertFalse(self.state.exists())
        self.assertIn("pinned", m.summary())
        before = self.pins.items[:]
        m.migrate(path=True)
        self.assertEqual((self.apps / OLD).read_text(), migration.MASK)
        self.assertEqual(self.pins.items[1], "jaer.desktop")
        self.assertFalse(self.link.is_symlink())
        self.assertEqual(m.backup.readlink(), self.old / "jaer")
        self.check().rollback()
        self.assertEqual(self.link.readlink(), self.old / "jaer")
        self.assertEqual(self.pins.items, before)
        self.assertEqual((self.apps / OLD).read_text(), self.text)
        self.assertFalse(m.journal.exists())

    def test_system_only_and_edited_pins(self):
        m = self.check()
        m.migrate()
        self.assertTrue(self.link.is_symlink())
        self.pins.items.append("later.desktop")
        with self.assertRaisesRegex(RuntimeError, "favorites"):
            self.check().rollback()
        self.assertFalse((self.apps / OLD).exists())
        self.assertIn("later.desktop", self.pins.items)
        self.assertTrue(m.journal.exists())

    def test_authorization_cancel(self):
        def deny(*args):
            raise PermissionError("cancel")
        with self.assertRaises(PermissionError):
            self.check(deny).migrate(path=True)
        self.assertFalse((self.apps / OLD).exists())
        self.assertEqual(self.pins.items[1], OLD)
        self.assertTrue(self.link.is_symlink())
        self.assertFalse(self.check().journal.exists())

    def test_unrelated_installation(self):
        file(self.old / ".install4j/i4jparams.conf", "<config><general applicationId='other'/></config>")
        m = self.check()
        self.assertFalse(m.legacy)
        with self.assertRaises(RuntimeError):
            m.migrate()
        self.assertFalse(self.state.exists())

    def test_preinst(self):
        def guard(op):
            return subprocess.run(["sh", HERE / "preinst.sh", op], env=dict(os.environ, DPKG_ROOT=str(self.root)),
                                  capture_output=True).returncode
        self.assertNotEqual(guard("install"), 0)
        shutil.rmtree(self.new)
        self.assertNotEqual(guard("install"), 0)  # unowned /usr/bin/jaer
        (self.root / "usr/bin/jaer").unlink()
        file(self.new / ".jaer-packaged-install", "deb\n")
        self.assertEqual(guard("install"), 0)
        app(self.new, 37)
        self.assertNotEqual(guard("upgrade"), 0)
        app(self.new, 45)
        self.assertEqual(guard("upgrade"), 0)

    def test_manual_edits_survive(self):
        m = self.check()
        m.migrate()
        file(self.apps / OLD, "subsequent user change")
        with self.assertRaises(RuntimeError):
            self.check().rollback()
        self.assertEqual((self.apps / OLD).read_text(), "subsequent user change")

    def test_no_clobber(self):
        m = self.check()
        m.backup.symlink_to("unrelated")
        with self.assertRaises(RuntimeError):
            m.migrate(path=True)
        self.assertEqual(m.backup.readlink(), Path("unrelated"))
        self.assertTrue(self.link.is_symlink())

    @unittest.skipUnless(os.getenv("JAER_TEST_DEB_ROOT"), "optional real install4j desktop fixture")
    def test_existing_installation(self):
        # Copy only the old desktop entry. The real install and favorites are read-only.
        src = Path(os.environ["JAER_TEST_DEB_ROOT"]).resolve()
        old_home = Path.home()
        original = old_home / ".local/share/applications" / OLD
        self.assertEqual(migration.installation(old_home / "jAER", "37"), "3.9.0")
        self.assertEqual(migration.installation(src / "opt/jAER", "45"), "3.10.0")
        self.assertEqual(Path("/usr/local/bin/jaer").readlink(), old_home / "jAER/jaer")
        shutil.rmtree(self.root / "opt")
        (self.root / "opt").symlink_to(src / "opt")
        shutil.copyfile(src / "usr/bin/jaer", self.root / "usr/bin/jaer")
        self.link.unlink()
        self.link.symlink_to(Path("/usr/local/bin/jaer").readlink())
        (self.system_apps / OLD).unlink()
        blob = original.read_bytes()
        file(self.apps / OLD, original.read_text())
        self.pins.items = list(migration.preferences().get_strv("favorite-apps"))
        before = self.pins.items[:]
        self.assertIn(OLD, before)
        self.home = old_home
        m = self.check()
        print(m.summary())
        self.assertTrue(m.ready())
        self.assertEqual(m.target, old_home / "jAER/jaer")
        m.migrate(path=True)
        self.assertIn(migration.NEW_ID, self.pins.items)
        self.assertNotIn(OLD, self.pins.items)
        self.assertEqual((self.apps / OLD).read_text(), migration.MASK)
        self.check().rollback()
        self.assertEqual(before, self.pins.items)
        self.assertEqual((self.apps / OLD).read_bytes(), blob)
        self.assertEqual(original.read_bytes(), blob)
        self.assertEqual(migration.preferences().get_strv("favorite-apps"), before)
        self.assertEqual(self.link.readlink(), Path("/usr/local/bin/jaer").readlink())

    def test_install_session_switch_and_later_command(self):
        m = self.check()
        migration.switch_desktop(m)
        self.assertEqual(self.pins.items, ["editor.desktop", migration.NEW_ID, "files.desktop"])
        self.assertTrue(self.link.is_symlink())
        self.assertEqual((self.apps / OLD).read_text(), migration.MASK)
        migration.switch_desktop(self.check())
        migration.switch_command(self.check())
        self.assertFalse(self.link.is_symlink())
        self.check().rollback()
        self.assertTrue(self.link.is_symlink())
        self.assertIn(OLD, self.pins.items)

    def test_automatic_switch_respects_prior_decision(self):
        m = self.check()
        m.save({"decision": "keep"})
        migration.switch_desktop(m)
        self.assertIn(OLD, self.pins.items)
        self.assertFalse((self.apps / OLD).exists())

    def test_no_desktop_entry_no_migration(self):
        (self.system_apps / OLD).unlink()
        m = self.check()
        migration.switch_desktop(m)
        self.assertFalse(m.journal.exists())

    def test_system_cancel_keeps_completed_desktop_switch(self):
        migration.switch_desktop(self.check())
        def deny(*args):
            raise PermissionError("cancel")
        with self.assertRaises(PermissionError):
            migration.switch_command(self.check(deny))
        self.assertIn(migration.NEW_ID, self.pins.items)
        self.assertTrue(self.link.is_symlink())
        self.assertNotIn("target", migration.json.loads(self.check().journal.read_text()))
        self.check().rollback()
        self.assertIn(OLD, self.pins.items)

    @unittest.skipUnless(os.getenv("JAER_TEST_GTK"), "requires GTK and an isolated display")
    def test_dialog_switches_only_on_request(self):
        import gi
        gi.require_version("Gtk", "3.0")
        from gi.repository import Gtk, GLib

        def respond(code):
            for window in Gtk.Window.list_toplevels():
                if isinstance(window, Gtk.Dialog) and window.get_visible():
                    window.response(code)
                    return False
            return True

        migration.switch_desktop(self.check())
        GLib.idle_add(respond, Gtk.ResponseType.CLOSE)
        migration.dialog(self.check())
        self.assertTrue(self.link.is_symlink())
        GLib.idle_add(respond, Gtk.ResponseType.YES)
        migration.dialog(self.check())
        self.assertFalse(self.link.is_symlink())
        self.check().rollback()
        self.assertIn(OLD, self.pins.items)


if __name__ == "__main__":
    unittest.main()
