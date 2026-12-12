#!/usr/bin/env python3
"""Collect every localised string key used by the Android sources.

Reads `packText("key", "fallback")`, `str("key", "fallback")`,
`pack.strings.get("key", "fallback")` and `strings.get(key, fallback)` and
writes the Chinese fallback table to app/src/main/assets/i18n/zh.json.
"""
import json
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
SRC = ROOT / "app/src/main/java/com/linuxwff/pigapp"
OUT = ROOT / "app/src/main/assets/i18n/zh.json"
EXTRA = ROOT / "tools/i18n_extra.json"

CALL = re.compile(
    r'(?<![.\w])(?:packText|packString|str|text|I18n\.t)\s*\(\s*'
    r'"((?:[^"\\]|\\.)*)"\s*,\s*'
    r'"((?:[^"\\]|\\.)*)"'
    r'|(?<![.\w])(?:pack\.strings\.get|ui\.uiPack\.strings\.get|AppViewModel\.packString)\s*\(\s*'
    r'"((?:[^"\\]|\\.)*)"\s*,\s*'
    r'"((?:[^"\\]|\\.)*)"',
    re.S,
)


def unescape(s: str) -> str:
    return s.replace('\\"', '"').replace("\\n", "\n").replace("\\\\", "\\")


def main() -> int:
    table: dict[str, str] = {}
    conflicts: dict[str, set[str]] = {}
    for path in sorted(SRC.rglob("*.kt")):
        text = path.read_text(encoding="utf-8")
        for first, second, third, fourth in CALL.findall(text):
            key, fallback = (first, second) if first else (third, fourth)
            key, fallback = unescape(key), unescape(fallback)
            prev = table.get(key)
            if prev is not None and prev != fallback:
                conflicts.setdefault(key, {prev}).add(fallback)
            table.setdefault(key, fallback)
    if EXTRA.is_file():
        for key, fallback in json.loads(EXTRA.read_text(encoding="utf-8")).items():
            table.setdefault(key, fallback)
    nested: dict = {}
    for key in sorted(table):
        node = nested
        parts = key.split(".")
        for part in parts[:-1]:
            node = node.setdefault(part, {})
            if not isinstance(node, dict):
                raise SystemExit(f"key collision at {key}")
        node[parts[-1]] = table[key]
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text(json.dumps(nested, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"{len(table)} keys -> {OUT.relative_to(ROOT)}")
    for key, values in sorted(conflicts.items()):
        print(f"conflict {key}: {sorted(values)!r}", file=sys.stderr)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
