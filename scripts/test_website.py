"""Offline tests of the release picker used by GitHub Pages."""
import runpy
import unittest
from pathlib import Path

bake = runpy.run_path(str(Path(__file__).resolve().parents[1] / "website/bake-latest.py"))


def release(*names):
    return {"tag_name": "3.10.1", "assets": [
        {"name": name, "browser_download_url": "https://example.org/" + name}
        for name in names]}


class Downloads(unittest.TestCase):
    def test_retired_shell_installer_cannot_replace_deb(self):
        deb = "jAER_linux-amd64_3_10_0.deb"
        data = bake["pick_assets"](release(deb, "jAER_unix_3_10_0.sh"))
        self.assertEqual(data["linux"]["name"], deb)
        self.assertNotIn("fedora", data)

    def test_fedora_and_debian_are_distinct(self):
        rpm = "jaer-3.10.1-1.x86_64.rpm"
        deb = "jAER_linux-amd64_3_10_1.deb"
        data = bake["pick_assets"](release(rpm, deb, "jaer-3.10.1-1.src.rpm"))
        self.assertEqual(data["linux"]["name"], deb)
        self.assertEqual(data["fedora"]["name"], rpm)

    def test_draft_cannot_appear_as_snapshot_or_prerelease(self):
        draft = dict(release("jaer-3.10.1-1.x86_64.rpm"), draft=True, prerelease=True)
        self.assertIsNone(bake["pick_snapshot"](dict(draft, tag_name="snapshot"), {}))
        self.assertIsNone(bake["pick_newer_prerelease"]([dict(draft, tag_name="3.10.1-rc.1")], {}))


if __name__ == "__main__":
    unittest.main()
