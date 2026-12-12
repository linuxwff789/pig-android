**English** · [简体中文](secrets.zh-CN.md)

# Secret masking

Credentials written as literal rules never reach the model. The relay replaces
them with a stable placeholder in everything the app sends to pig, and the
`pigkit/secrets` extension puts the real value back into tool arguments right
before a tool runs.

```
app prompt:  "use sk-live-1234"      → pig sees: "use $$OPENAI_API_KEY_A1B2$$"
model calls: bash curl -H ...$$OPENAI_API_KEY_A1B2$$...
extension:   arguments restored      → bash receives the real key
```

The model therefore never sees the value, and the tools still work.

## What is masked, and where

| Rule | App display | Model context |
| --- | --- | --- |
| `secrets.yml` `type: plain` | placeholder | placeholder (restored before tools) |
| environment variables with a credential name | placeholder | placeholder (restored before tools) |
| `secrets.yml` `type: regex` | placeholder | **real value** |
| built-in token shapes (GitHub, GitLab, OpenAI, Anthropic) | placeholder | **real value** |

Regex and built-in rules are display-only. A placeholder is a one-way hash, so
the extension cannot reverse a value it never saw, and the relay cannot hand it
over without writing the secret somewhere the model could read. To protect such
a value from the model, put it in `secrets.yml` as a `plain` entry.

## Where rules come from

| Path | Scope |
| --- | --- |
| `<cwd>/.pig/secrets.yml` | this project |
| `~/.pig/secrets.yml` | every session |
| `<cwd>/.pig/secrets.json` / `~/.pig/secrets.json` | same, JSON |

Environment variables are collected when the name matches
`KEY`, `SECRET`, `TOKEN`, `PASSWORD`, `PASS`, `AUTH`, `CREDENTIAL`, `PRIVATE` or
`OAUTH` and the value is at least 8 characters.

```yaml
# ~/.pig/secrets.yml
- type: plain
  content: sk-live-1234567890
  friendlyName: OPENAI_API_KEY
```

`friendlyName` becomes the placeholder prefix; values shorter than 8 characters
are never replaced. `mode: replace` entries are skipped.

## Placeholders and the key

`$$[FRIENDLY_]HASH$$` where `HASH` is 12 characters of `sha256(key + secret)`:

- the same secret always gets the same placeholder, across restarts and
  sessions;
- the key is random 32 bytes in `~/.pig/state/secret-placeholder.key` (`0600`,
  created on first use by the relay and read by the extension). Deleting it
  gives every secret a new placeholder on the next relay start.

The relay appends a short note to pig's system prompt so the model knows a
placeholder is a credential to pass through untouched.

Set `PIG_RELAY_MASK_SECRETS=0` to turn masking off.

**Limit:** the model has a shell. If it deliberately reads
`~/.pig/secrets.yml`, it sees the value. This protects conversations,
transcripts, screenshots and logs; it is not a sandbox.
