#!/usr/bin/env python3
"""Report Chinese string literals that are not wrapped in packText()/str().

Used to keep the localisation work list honest: multi-line packText() calls are
handled by matching the whole call, not by looking at single lines.
"""
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
SRC = ROOT / "app/src/main/java/com/linuxwff/pigapp"
CALL_PREFIXES = (
    "packText(", "packString(", "str(", "text(", "I18n.t(", "AppViewModel.packString(", "pack.strings.get(", "strings.get(",
)
LIT = re.compile(r'"((?:[^"\\]|\\.)*)"')


def skip_call(text: str, start: int) -> int:
    """Return the index after the closing paren of the call starting at start."""
    depth = 0
    i = start
    in_str = False
    while i < len(text):
        c = text[i]
        if in_str:
            if c == "\\":
                i += 2
                continue
            if c == '"':
                in_str = False
        elif c == '"':
            in_str = True
        elif c == "(":
            depth += 1
        elif c == ")":
            depth -= 1
            if depth == 0:
                return i + 1
        i += 1
    return len(text)


def strip_comments(text: str) -> str:
    """Blank out // and /* */ comments, keeping strings intact."""
    out = []
    i = 0
    n = len(text)
    while i < n:
        c = text[i]
        if c == "/" and i + 1 < n and text[i + 1] == "/":
            while i < n and text[i] != "\n":
                out.append(" ")
                i += 1
            continue
        if c == "/" and i + 1 < n and text[i + 1] == "*":
            end = text.find("*/", i + 2)
            end = n if end < 0 else end + 2
            out.append("".join("\n" if ch == "\n" else " " for ch in text[i:end]))
            i = end
            continue
        if c == '"':
            if text.startswith('"""', i):
                end = text.find('"""', i + 3)
                end = n if end < 0 else end + 3
                out.append(text[i:end])
                i = end
                continue
            j = i + 1
            while j < n:
                if text[j] == "\\":
                    j += 2
                    continue
                if text[j] == '"':
                    j += 1
                    break
                j += 1
            out.append(text[i:j])
            i = j
            continue
        out.append(c)
        i += 1
    return "".join(out)


def scan(path: pathlib.Path):
    text = strip_comments(path.read_text(encoding="utf-8"))
    masked = list(text)
    for prefix in CALL_PREFIXES:
        pos = 0
        while True:
            idx = text.find(prefix, pos)
            if idx < 0:
                break
            end = skip_call(text, idx + len(prefix) - 1)
            for j in range(idx, end):
                masked[j] = "\n" if text[j] == "\n" else " "
            pos = end
    masked = "".join(masked)
    out = []
    for m in LIT.finditer(masked):
        s = m.group(1)
        if re.search(r"[\u4e00-\u9fff]", s):
            line = masked.count("\n", 0, m.start()) + 1
            out.append((line, s))
    return out


def main():
    total = 0
    for path in sorted(SRC.rglob("*.kt")):
        hits = scan(path)
        if not hits:
            continue
        rel = path.relative_to(ROOT)
        print(f"== {rel} ({len(hits)})")
        for line, s in hits:
            print(f"  {line}: {s[:100]}")
        total += len(hits)
    print(f"\nTOTAL {total}")


if __name__ == "__main__":
    raise SystemExit(main())
