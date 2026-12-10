#!/usr/bin/env python3
"""Builds the localized home pages of headlink-app.dev.

    python3 tools/site/build.py          # writes site/index.html, site/es/index.html, …
    python3 tools/site/build.py --check  # fails if a page is out of date or a language misses a key

The pages are generated from template.html and strings/<lang>.json and committed: GitHub Pages serves site/ as is.
Every language file must have exactly the keys of strings/en.json. Values are HTML (they are ours, not escaped);
{{root}} inside a value is the path back to site/ ("" or "../").
"""

import json
import re
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
SITE = HERE.parent.parent / "site"
BASE = "https://headlink-app.dev/"

# code, folder, html lang, hreflang, og:locale, dir, native name, font to preload (from site/)
LANGUAGES = [
    ("en", "", "en", "en", "en_US", "ltr", "English", "fonts/chakra-petch-latin-700-normal.woff2"),
    ("es", "es/", "es", "es", "es_LA", "ltr", "Español", "fonts/chakra-petch-latin-700-normal.woff2"),
    ("ru", "ru/", "ru", "ru", "ru_RU", "ltr", "Русский", "fonts/exo-2-cyrillic-700-normal.woff2"),
    ("ar", "ar/", "ar", "ar", "ar_AR", "rtl", "العربية", "fonts/noto-kufi-arabic-arabic-700-normal.woff2"),
    ("zh", "zh/", "zh-CN", "zh-Hans", "zh_CN", "ltr", "简体中文", None),
]


def alternates():
    lines = [f'<link rel="alternate" hreflang="{h}" href="{BASE}{folder}">'
             for _, folder, _, h, *_ in LANGUAGES]
    lines.append(f'<link rel="alternate" hreflang="x-default" href="{BASE}">')
    return "\n".join(lines)


def switcher(current, root, label):
    items = []
    for code, folder, lang, h, _, _, name, _ in LANGUAGES:
        here = ' aria-current="page"' if code == current else ""
        items.append(f'      <li><a href="{root}{folder}" hreflang="{h}" lang="{lang}"{here}>{name}</a></li>')
    name = next(n for c, *_, n, _ in LANGUAGES if c == current)
    return ("<details class=\"langs\">\n"
            f"    <summary><span class=\"visually-hidden\">{label}: </span>{name}</summary>\n"
            "    <ul>\n" + "\n".join(items) + "\n    </ul>\n  </details>")


def render(template, strings, lang_row):
    code, folder, lang, _, og, direction, _, font = lang_row
    root = "../" if folder else ""
    values = dict(strings)
    values.update(
        lang=lang, lang_file=code, dir=direction, og_locale=og, url=BASE + folder, root=root,
        alternates=alternates(), languages=switcher(code, root, strings["language"]),
        preload=(f'<link rel="preload" href="{root}{font}" as="font" type="font/woff2" crossorigin>' if font else ""),
        privacy_hreflang="" if code == "en" else ' hreflang="en"',
    )

    def fill(match):
        key = match.group(1)
        if key not in values:
            sys.exit(f"{code}: missing value for {{{{{key}}}}}")
        return values[key]

    page = re.sub(r"\{\{(\w+)\}\}", fill, template)
    return re.sub(r"\{\{root\}\}", root, page)  # {{root}} inside string values


def main():
    check = "--check" in sys.argv[1:]
    template = (HERE / "template.html").read_text(encoding="utf-8")
    reference = json.loads((HERE / "strings" / "en.json").read_text(encoding="utf-8"))
    stale = []
    for row in LANGUAGES:
        code, folder = row[0], row[1]
        strings = json.loads((HERE / "strings" / f"{code}.json").read_text(encoding="utf-8"))
        missing, extra = reference.keys() - strings.keys(), strings.keys() - reference.keys()
        if missing or extra:
            sys.exit(f"{code}.json: missing {sorted(missing)}, extra {sorted(extra)}")
        out = SITE / folder / "index.html"
        page = render(template, strings, row)
        if check:
            if not out.exists() or out.read_text(encoding="utf-8") != page:
                stale.append(str(out.relative_to(SITE.parent)))
        else:
            out.parent.mkdir(parents=True, exist_ok=True)
            out.write_text(page, encoding="utf-8")
            print(f"wrote {out.relative_to(SITE.parent)}")
    if stale:
        sys.exit("out of date (run python3 tools/site/build.py): " + ", ".join(stale))


if __name__ == "__main__":
    main()
