"""Offline tests for the initial release and the Ant re-upload path."""

import hashlib
import json
from pathlib import Path
import runpy
import subprocess
import tempfile
import unittest
from unittest.mock import patch

renderer = runpy.run_path(str(Path(__file__).with_name("render-release-notes.py")))
render = renderer["render"]
TOKEN = renderer["TOKEN"]
NAME = "jAER_linux-amd64_3_10_1.deb"
NOTES = f"[{NAME}](https://github.com/SensorsINI/jaer/releases/download/3.10.1/{NAME}) | {TOKEN}"
DATA = b"test package"
SHA = hashlib.sha256(DATA).hexdigest()
ASSET = {"name": NAME, "state": "uploaded", "digest": "sha256:" + SHA}


class ReleaseNotesTests(unittest.TestCase):
    def test_build_hashes_exact_installer_and_updates_rc_links(self):
        with tempfile.TemporaryDirectory() as temp:
            dist = Path(temp)
            (dist / "other.deb").write_bytes(b"other")
            with self.assertRaises(FileNotFoundError):
                render(NOTES, "3.10.1", dist)
            (dist / NAME).write_bytes(DATA)
            self.assertEqual(render(NOTES, "3.10.1", dist), NOTES.replace(TOKEN, SHA))
            rc = render(NOTES, "3.10.1-rc.2", dist)
            self.assertIn("/download/3.10.1-rc.2/" + NAME, rc)
            self.assertIn(SHA, rc)

    @patch("subprocess.check_output")
    def test_ant_reads_only_matching_uploaded_asset(self, view):
        view.return_value = json.dumps({"assets": [dict(ASSET, name="other.deb"), ASSET]})
        self.assertEqual(render(NOTES, "3.10.1"), NOTES.replace(TOKEN, SHA))
        view.assert_called_once_with(["gh", "release", "view", "3.10.1", "--json", "assets"])

    @patch("subprocess.check_output")
    def test_reject_missing_duplicate_unfinished_or_invalid(self, view):
        for assets in ([], [ASSET, ASSET], [dict(ASSET, state="new")],
                       [dict(ASSET, digest="sha256:broken")]):
            with self.subTest(assets=assets), self.assertRaises(ValueError):
                view.return_value = json.dumps({"assets": assets})
                render(NOTES, "3.10.1")

    @patch("subprocess.check_output")
    def test_missing_digest_downloads_same_tag(self, view):
        view.return_value = json.dumps({"assets": [dict(ASSET, digest=None)]})

        def download(cmd, check):
            self.assertEqual(cmd[:-1], ["gh", "release", "download", "3.10.1-rc.1",
                                        "--pattern", NAME, "--dir"])
            self.assertTrue(check)
            (Path(cmd[-1]) / NAME).write_bytes(DATA)

        with patch("subprocess.run", side_effect=download):
            self.assertIn(SHA, render(NOTES, "3.10.1-rc.1"))

    @patch.object(subprocess, "check_output")
    def test_offline_preview_and_legacy(self, view):
        self.assertEqual(render("Original notes", "3.0"), "Original notes")
        with self.assertRaises(ValueError):
            render("Unsigned · SHA-256<br>" + SHA, "3.10.1")
        self.assertIn("pending build", render(NOTES, "3.10.1", preview=True))
        for body, tag in ((NOTES, "3.10.2"), (NOTES + TOKEN, "3.10.1"), (NOTES, "--help")):
            with self.assertRaises(ValueError):
                render(body, tag)
        view.assert_not_called()


if __name__ == "__main__":
    unittest.main()
