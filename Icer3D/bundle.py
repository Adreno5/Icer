"""Update just the generated section of the existing single page, or check it for drift."""
import argparse
import base64
import gzip
from pathlib import Path

ROOT = Path(__file__).resolve().parent
PAGE = ROOT.parent / "index.html"
START, END = "<!-- ICER3D:BEGIN -->", "<!-- ICER3D:END -->"


def content(name):
    return (ROOT / name).read_text("utf8").strip()


def render(page):
    if page.count(START) != 1 or page.count(END) != 1:
        raise ValueError("Expected one workbench region in index.html")
    before, after = page.split(START)[0], page.split(END)[1]
    panel = content("panel.html").replace("/* ICER_CSS */", content("panel.css"))
    engine = "\n".join(content("icer-" + part + ".js") for part in ("parkour", "course", "driver", "experiments"))
    source = content("vendor/three.js").encode()
    compressed = base64.b64encode(gzip.compress(source, compresslevel=9, mtime=0)).decode("ascii")
    ui = "\n".join((content("scene.js"), content("panel.js"))).replace("__THREE_GZIP__", compressed)
    license_text = content("vendor/THREE-LICENSE.txt").replace("--", "- -")
    return "\n".join([before + START, "<!--\n" + license_text + "\n-->", panel,
                      '<script id="icer-3d-engine">', engine, '</script>',
                      '<script id="icer-3d-ui">', "(() => {", "'use strict';",
                      "if (typeof document.createElement !== 'function') return;",
                      ui, "})();", "</script>", END + after])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true")
    args = parser.parse_args()
    old = PAGE.read_text("utf8")
    new = render(old)
    if args.check and old != new:
        raise SystemExit("Stale index.html. Run python Icer3D/bundle.py")
    if old != new:
        PAGE.write_text(new, encoding="utf8", newline="\n")
    print(f"Icer 3D OK ({len(new)} characters)")
