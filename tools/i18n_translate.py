#!/usr/bin/env python3
"""Translate the bundled Chinese table into English with the DeepSeek API.

Reads app/src/main/assets/i18n/zh.json, calls the chat completions endpoint in
batches and writes app/src/main/assets/i18n/en.json. Results are cached in
tools/.i18n-cache.json so a rerun only pays for missing or broken batches.

The script refuses to write a table whose keys or {placeholders} differ from
the Chinese source: a broken placeholder would ship a literal "{name}" to
users.
"""
import json
import os
import pathlib
import re
import sys
import time
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parent.parent
ZH = ROOT / "app/src/main/assets/i18n/zh.json"
EN = ROOT / "app/src/main/assets/i18n/en.json"
CACHE = ROOT / "tools/.i18n-cache.json"
BATCH = 40
ENDPOINT = "https://api.deepseek.com/v1/chat/completions"

SYSTEM = """You translate the user interface of PiG, an Android chat client for
a coding agent that runs inside Termux (the project is "pig", its daemon is
"pig-relay"). Output ONLY a JSON object: the same keys, English values.

Rules:
- Keep every {placeholder} exactly as written (e.g. {name}, {count}, {error}).
- Keep \\n escapes and surrounding spaces (some labels are "  ·  {x}%").
- Never translate these words: pig, PiG, pig-relay, Termux, relay, UI pack,
  pack, provider, WebDAV, AList, GitHub, GitHub Actions, Go, JSON, API,
  API Key, token, tokens, session file, model, reasoning, prompt, cache,
  F-Droid, Android, Download, ZIP, TLS, HTTP, HTTPS, URL, baseUrl.
- Model/provider names stay as they are.
- Write concise, natural Android UI English. Prefer the imperative mood on
  buttons ("Delete", "Retry", "Save"). Do not add a trailing period unless the
  Chinese has one.
- Keep the meaning precise: 会话 = session, 上下文 = context, 压缩 = compaction
  (verb: compact), 扩展 = extension, 插件 = plugin, 供应商 = provider,
  思考档位 = thinking level, 插队指令 = steering message, 追问 = follow-up,
  保活 = keep-alive, 备份 = backup, 归档 = archive, 恢复 = restore,
  诊断日志 = diagnostics log, 面板 = panel, 皮肤 = skin.
- Output the object only, no markdown fences, no explanation."""


def flatten(node, prefix="") -> dict:
    out = {}
    for key, value in node.items():
        full = f"{prefix}.{key}" if prefix else key
        if isinstance(value, dict):
            out.update(flatten(value, full))
        else:
            out[full] = value
    return out


def nest(flat: dict) -> dict:
    root = {}
    for key in sorted(flat):
        parts = key.split(".")
        node = root
        for part in parts[:-1]:
            node = node.setdefault(part, {})
        node[parts[-1]] = flat[key]
    return root


def placeholders(text: str) -> set:
    return set(re.findall(r"\{[A-Za-z0-9_.]+\}", text))


def api_key() -> str:
    path = pathlib.Path.home() / ".pig/agent/custom-endpoints.json"
    data = json.loads(path.read_text(encoding="utf-8"))
    return data["providers"]["deepseek"]["apiKey"]


def translate(keys: list, zh: dict, key: str) -> dict:
    payload = {k: zh[k] for k in keys}
    body = {
        "model": "deepseek-chat",
        "temperature": 0,
        "messages": [
            {"role": "system", "content": SYSTEM},
            {"role": "user", "content": json.dumps(payload, ensure_ascii=False)},
        ],
    }
    req = urllib.request.Request(
        ENDPOINT,
        data=json.dumps(body).encode(),
        headers={
            "Authorization": f"Bearer {key}",
            "Content-Type": "application/json",
        },
    )
    with urllib.request.urlopen(req, timeout=180) as response:
        data = json.loads(response.read().decode())
    text = data["choices"][0]["message"]["content"].strip()
    if text.startswith("```"):
        text = re.sub(r"^```[a-z]*\n?|\n?```$", "", text).strip()
    return json.loads(text)


def main() -> int:
    zh = flatten(json.loads(ZH.read_text(encoding="utf-8")))
    cache = json.loads(CACHE.read_text(encoding="utf-8")) if CACHE.is_file() else {}
    pending = [k for k in zh if k not in cache]
    print(f"{len(zh)} keys, {len(pending)} pending")
    key = api_key()
    for start in range(0, len(pending), BATCH):
        chunk = pending[start : start + BATCH]
        for attempt in range(3):
            try:
                out = translate(chunk, zh, key)
            except Exception as exc:  # noqa: BLE001 - retry the whole chunk
                print(f"batch {start}: {exc}; retrying", file=sys.stderr)
                time.sleep(2 + attempt * 3)
                continue
            missing = [k for k in chunk if k not in out]
            bad_ph = [
                k for k in chunk
                if k in out and placeholders(zh[k]) != placeholders(str(out[k]))
            ]
            if not missing and not bad_ph:
                for k in chunk:
                    cache[k] = str(out[k])
                CACHE.write_text(
                    json.dumps(cache, ensure_ascii=False, indent=2, sort_keys=True),
                    encoding="utf-8",
                )
                print(f"batch {start}-{start + len(chunk) - 1}: ok")
                break
            print(f"batch {start}: missing={missing} ph={bad_ph}", file=sys.stderr)
        else:
            print(f"batch {start}: gave up", file=sys.stderr)
            return 1
    en = nest(cache)
    EN.write_text(json.dumps(en, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"wrote {EN.relative_to(ROOT)} ({len(cache)} keys)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
