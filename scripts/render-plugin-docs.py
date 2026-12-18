#!/usr/bin/env python3
"""Render the bundled plugin development Markdown into in-app HTML and plain text.

Usage:
    python3 scripts/render-plugin-docs.py [SOURCE.md]

Requires: markdown, beautifulsoup4 (pip install markdown beautifulsoup4).

Outputs (under app/src/main/assets/docs):
    plugin-development.md   exact Markdown source (bundled for reference)
    plugin-development.html offline HTML shown in the app dialog
    plugin-development.txt  full plain-text copy/export content

When updating the plugin development document, run this script before committing.
"""

from __future__ import annotations

import argparse
import hashlib
import re
from pathlib import Path

import markdown
from bs4 import BeautifulSoup, NavigableString, Tag

ROOT = Path(__file__).resolve().parent.parent
OUT_DIR = ROOT / "app/src/main/assets/docs"
TITLE = "Dioxamine 增强版插件开发文档"


def latest_source() -> Path:
    """Locate the highest-versioned complete plugin guide under docs/enhanced."""
    candidates = []
    for path in (ROOT / "docs/enhanced").glob("Dioxamine增强版插件开发文档-v*-完整版.md"):
        match = re.search(r"-v(\d+(?:\.\d+)*)-完整版\.md$", path.name)
        if match:
            candidates.append((tuple(int(part) for part in match.group(1).split(".")), path))
    if not candidates:
        raise SystemExit("no versioned plugin development guide found")
    return max(candidates, key=lambda item: item[0])[1]


DEFAULT_SOURCE = latest_source()

HTML_TEMPLATE = """<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">
<meta name="color-scheme" content="light dark">
<title>{{TITLE}}</title>
<!-- source-sha256: {{SHA}} -->
<style>
:root {
  --text: #1b1b1f;
  --link: #6750A4;
  --code-bg: #ece6f0;
  --border: #cac4d0;
}
* { box-sizing: border-box; }
html { -webkit-text-size-adjust: 100%; }
body {
  margin: 0;
  padding: 16px 16px 24px;
  background: transparent;
  color: var(--text);
  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, "Noto Sans SC", "MiSans", Arial, sans-serif;
  font-size: 15px;
  line-height: 1.65;
  overflow-wrap: anywhere;
}
h1, h2, h3, h4, h5, h6 { line-height: 1.3; margin: 1.25em 0 0.5em; font-weight: 700; }
h1 { font-size: 1.55em; padding-bottom: 0.3em; border-bottom: 1px solid var(--border); }
h2 { font-size: 1.3em; padding-bottom: 0.25em; border-bottom: 1px solid var(--border); }
h3 { font-size: 1.12em; }
p { margin: 0.65em 0; }
a { color: var(--link); text-decoration: underline; }
code {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, "Noto Sans Mono", monospace;
  font-size: 0.9em;
  background: var(--code-bg);
  padding: 0.12em 0.32em;
  border-radius: 4px;
}
pre {
  background: var(--code-bg);
  padding: 12px;
  border-radius: 8px;
  overflow-x: auto;
  margin: 0.8em 0;
}
pre code {
  display: block;
  padding: 0;
  background: transparent;
  font-size: 0.85em;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}
.table-wrap { overflow-x: auto; margin: 0.8em 0; }
table { border-collapse: collapse; min-width: 100%; font-size: 0.9em; }
th, td { border: 1px solid var(--border); padding: 6px 8px; text-align: left; vertical-align: top; }
th { background: var(--code-bg); font-weight: 600; }
blockquote { margin: 0.8em 0; padding: 0.2em 0.9em; border-left: 4px solid var(--border); color: var(--text); opacity: 0.85; }
ul, ol { padding-left: 1.5em; margin: 0.6em 0; }
li { margin: 0.2em 0; }
hr { border: 0; border-top: 1px solid var(--border); margin: 1.5em 0; }
img { max-width: 100%; height: auto; }
</style>
</head>
<body>
{{BODY}}
</body>
</html>
"""


def inline_text(node: object) -> str:
    if isinstance(node, NavigableString):
        return str(node)
    if not isinstance(node, Tag):
        return ""
    name = node.name.lower()
    if name in ("script", "style"):
        return ""
    if name == "br":
        return "\n"
    if name == "img":
        return str(node.get("alt", ""))
    if name == "a":
        text = " ".join("".join(inline_text(child) for child in node.children).split())
        href = str(node.get("href", "")).strip()
        if href.startswith(("http://", "https://")) and href not in text:
            return f"{text} ({href})" if text else href
        return text
    return "".join(inline_text(child) for child in node.children)


def block_text(node: object) -> str:
    if isinstance(node, NavigableString):
        return str(node) if str(node).strip() else ""
    if not isinstance(node, Tag):
        return ""
    name = node.name.lower()
    if name in ("script", "style"):
        return ""
    if name in ("h1", "h2", "h3", "h4", "h5", "h6"):
        return "\n\n" + inline_text(node).strip() + "\n\n"
    if name == "p":
        return inline_text(node).strip() + "\n\n"
    if name == "pre":
        text = node.get_text()
        return "\n" + text.strip("\n") + "\n\n"
    if name in ("ul", "ol"):
        lines = []
        for index, li in enumerate(node.find_all("li", recursive=False), 1):
            prefix = "• " if name == "ul" else f"{index}. "
            content = " ".join(inline_text(li).split())
            if content:
                lines.append(prefix + content)
        return "\n".join(lines) + "\n\n"
    if name == "table":
        rows = []
        for tr in node.find_all("tr"):
            cells = [
                " ".join(inline_text(cell).split())
                for cell in tr.find_all(["th", "td"], recursive=False)
            ]
            if cells:
                rows.append(" | ".join(cells))
        return "\n".join(rows) + "\n\n"
    if name == "blockquote":
        content = inline_text(node).strip()
        return ("\n" + content + "\n\n") if content else ""
    if name == "hr":
        return "\n" + ("─" * 40) + "\n\n"
    if name == "br":
        return "\n"
    if name in ("div", "html", "body", "section", "article", "main"):
        return "".join(block_text(child) for child in node.children)
    return "".join(block_text(child) for child in node.children)


def render(source: Path) -> tuple[str, str, str]:
    markdown_text = source.read_text(encoding="utf-8")
    html_body = markdown.markdown(
        markdown_text,
        extensions=["tables", "fenced_code", "sane_lists", "toc"],
    )
    soup = BeautifulSoup(html_body, "html.parser")
    for table in soup.find_all("table"):
        wrapper = soup.new_tag("div")
        wrapper["class"] = "table-wrap"
        table.wrap(wrapper)
    body_html = str(soup)

    plain = "".join(block_text(child) for child in soup.children)
    plain = re.sub(r"\n{3,}", "\n\n", plain).strip() + "\n"

    digest = hashlib.sha256(markdown_text.encode("utf-8")).hexdigest()
    html = (
        HTML_TEMPLATE.replace("{{TITLE}}", TITLE)
        .replace("{{SHA}}", digest)
        .replace("{{BODY}}", body_html)
    )
    return markdown_text, html, plain


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", nargs="?", type=Path, default=DEFAULT_SOURCE)
    args = parser.parse_args()
    source = args.source.resolve()
    if not source.is_file():
        raise SystemExit(f"source not found: {source}")

    markdown_text, html, plain = render(source)
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    (OUT_DIR / "plugin-development.md").write_text(markdown_text, encoding="utf-8")
    (OUT_DIR / "plugin-development.html").write_text(html, encoding="utf-8")
    (OUT_DIR / "plugin-development.txt").write_text(plain, encoding="utf-8")

    digest = hashlib.sha256(markdown_text.encode("utf-8")).hexdigest()
    print(f"source: {source}")
    print(f"sha256: {digest}")
    print(f"markdown: {len(markdown_text.encode('utf-8'))} bytes")
    print(f"html:     {len(html.encode('utf-8'))} bytes")
    print(f"text:     {len(plain.encode('utf-8'))} bytes")


if __name__ == "__main__":
    main()
