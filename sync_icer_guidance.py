"""Sync the standalone pages' Icer script and vanilla constants. --check never writes."""
import argparse
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parent
SOURCE = ROOT / "github/Website/icer-guidance.js"
PAGES = (ROOT / "index.html", SOURCE.with_name("index.html"), ROOT / "github/Minecraft Mod/Website/index.html")
CORE = (b"<!-- BEGIN INLINE: icer-guidance.js -->", b"<!-- END INLINE: icer-guidance.js -->")
MODEL = (b"// BEGIN SHARED: vanilla boat constants (edit the root page)", b"// END SHARED: vanilla boat constants")


def bounds(page, data, markers):
    begin, end = markers
    if data.count(begin) == data.count(end) == 1:
        first, last = data.index(begin) + len(begin), data.index(end)
        if first <= last:
            return first, last
    raise ValueError(f"{page}: expected one ordered marker pair for {begin.decode()}")


def as_newlines(data, nl):
    return data.replace(b"\r\n", b"\n").replace(b"\r", b"\n").replace(b"\n", nl)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="exit 1 if any embedded copy is stale")
    args = parser.parse_args()
    try:
        source = SOURCE.read_bytes()
        if not source.strip() or b"</script" in source.lower() or any(m in source for m in CORE + MODEL):
            raise ValueError(f"{SOURCE}: empty source or unsafe HTML/marker delimiter")
        pages = {page: page.read_bytes() for page in PAGES}
        first, last = bounds(PAGES[0], pages[PAGES[0]], MODEL)
        constants = pages[PAGES[0]][first:last]
        if not constants.strip():
            raise ValueError(f"{PAGES[0]}: empty canonical physics constants")
        changes = {}
        for page, old in pages.items():
            # Read the shell's convention, not the newlines of a possibly stale inline block.
            nl = b"\r\n" if old.partition(b"\n")[0].endswith(b"\r") else b"\n"
            first, last = bounds(page, old, MODEL)
            data = old[:first] + as_newlines(constants, nl) + old[last:]
            first, last = bounds(page, data, CORE)
            js = as_newlines(source, nl)
            block = nl + b'  <script id="icer-guidance">' + nl + js + b'</script>' + nl + b'  '
            new = data[:first] + block + data[last:]
            if old != new:
                changes[page] = new
        # Validate all three pages before writing any one of them.
        for page, new in changes.items():
            if not args.check:
                page.write_bytes(new)
            print(f"{'stale' if args.check else 'updated'}: {page}")
        if not changes:
            print("Icer and vanilla constants match (3/3).")
        return int(args.check and bool(changes))
    except (OSError, ValueError) as exc:
        print(exc, file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
