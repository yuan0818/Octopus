#!/usr/bin/env python3
"""Check local and same-repository links without making network requests.

MkDocs validates documentation anchors and navigation separately. This check
also covers source links and the Markdown entry points outside docs/.
"""

from html.parser import HTMLParser
from pathlib import Path
import subprocess
import sys
from urllib.parse import unquote, urlsplit

import markdown

ROOT = Path(__file__).resolve().parents[1]
REPO_PREFIXES = ("/yuan0818/Octopus/blob/main/", "/yuan0818/Octopus/tree/main/")


class Links(HTMLParser):
    def __init__(self):
        super().__init__()
        self.targets = []

    def handle_starttag(self, tag, attrs):
        attribute = {"a": "href", "img": "src"}.get(tag)
        if attribute:
            value = dict(attrs).get(attribute)
            if value:
                self.targets.append(value)


def sources():
    paths = {ROOT / name for name in ("README.md", "README.en.md", "CONTRIBUTING.md")}
    tracked = subprocess.check_output(
        ["git", "ls-files", "-z", "--cached", "--others", "--exclude-standard", "--", "*.md"], cwd=ROOT
    ).decode().split("\0")
    for name in filter(None, tracked):
        path = ROOT / name
        if path.is_file() and (name.startswith("docs/") or "本文已迁移至" in path.read_text(encoding="utf-8")):
            paths.add(path)
    return sorted(paths)


def main():
    failures = []
    checked = 0
    pages = sources()
    for path in pages:
        parser = Links()
        parser.feed(markdown.markdown(
            path.read_text(encoding="utf-8"),
            extensions=["fenced_code", "tables"],
        ))
        for href in parser.targets:
            url = urlsplit(href)
            target = None
            if url.netloc == "github.com":
                for prefix in REPO_PREFIXES:
                    if url.path.startswith(prefix):
                        target = ROOT / unquote(url.path[len(prefix):])
                        break
            elif not url.scheme and not url.netloc and url.path:
                target = path.parent / unquote(url.path)
            if target is None:
                continue
            checked += 1
            resolved = target.resolve()
            if not resolved.is_relative_to(ROOT) or not resolved.exists():
                failures.append(f"{path.relative_to(ROOT)}: missing target {href}")
    if failures:
        print("\n".join(failures), file=sys.stderr)
        return 1
    print(f"Checked {checked} local/repository links across {len(pages)} Markdown files.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
