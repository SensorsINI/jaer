"""Check GNOME Software discovery without installing a package."""
from pathlib import Path
import subprocess
import tempfile
import unittest
import xml.etree.ElementTree as ET


class DebianMetadataTest(unittest.TestCase):
    def test_catalog_maps_installed_component_to_packagekit(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            (root / "DEBIAN").mkdir()
            (root / "DEBIAN/control").write_text("Package: jaer\nDescription: old\n")
            script = Path(__file__).with_name("metadata.sh")
            subprocess.run(["bash", str(script.resolve()), folder], check=True)
            share = root / "usr/share"
            meta = ET.parse(share / "metainfo/org.jaerproject.jaer.metainfo.xml").getroot()
            catalog = ET.parse(share / "swcatalog/xml/org.jaerproject.jaer.xml").getroot()
            self.assertEqual(catalog.tag, "components")
            app, = catalog.findall("component")
            self.assertEqual(app.get("type"), "desktop-application")
            self.assertEqual(app.findtext("id"), meta.findtext("id"))
            self.assertEqual(app.findtext("pkgname"), "jaer")
            self.assertEqual(app.findtext("launchable[@type='desktop-id']"), "jaer.desktop")
            self.assertEqual(app.findtext("name"), "jAER")
            self.assertTrue(app.findtext("description/p"))
            self.assertEqual(app.findtext("project_license"), "LGPL-2.1-or-later")
            icon = app.findtext("icon[@type='stock']")
            self.assertEqual(icon, app.findtext("id"))
            self.assertTrue((share / "icons/hicolor/128x128/apps" / (icon + ".png")).is_file())
            image = app.find("screenshots/screenshot[@type='default']/image[@type='source']")
            self.assertTrue(image.text.startswith("https://"))
            self.assertTrue(image.text.endswith("/images/HotelBarDavis.png"))
            self.assertEqual((image.get("width"), image.get("height")), ("837", "713"))
            self.assertIsNone(meta.find("pkgname"))


if __name__ == "__main__":
    unittest.main()
