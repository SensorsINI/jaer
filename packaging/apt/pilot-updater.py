"""Copy only the two updater class families into the disposable older application."""
from pathlib import Path
import re
import sys
from zipfile import ZipFile


def backport(starter, snapshot):
    jar = Path("opt/jAER/dist/jAER.jar")
    old = starter / jar
    temporary = old.with_suffix(".pilot")
    family = re.compile(r"net/sf/jaer/JaerUpdaterInstall4j(?:Dialog)?(?:\$[^/]*)?\.class")
    with ZipFile(old) as original, ZipFile(snapshot / jar) as new:
        for name in ("JaerUpdaterInstall4j", "JaerUpdaterInstall4jDialog"):
            path = f"net/sf/jaer/{name}.class"
            original.getinfo(path)
            new.getinfo(path)
        if b"/usr/lib/jaer/update" not in new.read("net/sf/jaer/JaerUpdaterInstall4jDialog.class"):
            raise ValueError("Snapshot lacks the graphical updater")
        if any(re.match(r"META-INF/[^/]+\.(SF|RSA|DSA|EC)$", n, re.I) for n in original.namelist()):
            raise ValueError("Cannot backport into a signed JAR")
        with ZipFile(temporary, "w") as output:
            for source in (original, new):
                for entry in source.infolist():
                    if bool(family.fullmatch(entry.filename)) == (source is new):
                        output.writestr(entry, source.read(entry))
    temporary.replace(old)


if __name__ == "__main__":
    backport(Path(sys.argv[1]), Path(sys.argv[2]))
