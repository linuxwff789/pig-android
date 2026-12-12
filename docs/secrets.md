**English** · [简体中文](secrets.zh-CN.md)

# Secret masking

Credentials never reach the model. A `pigkit/secrets` extension runs on the
`context` event, which fires before every provider request and lets a handler
edit the message objects, and replaces each secret with a stable placeholder.
`tool_call` puts the real value back into the arguments right before the tool
runs, and `tool_result` masks a value a tool echoed back.

```
user:        "use sk-live-1234"          model sees: "use $$OPENAI_API_KEY_A1B2$$"
model calls: bash curl -H ...$$OPENAI_API_KEY_A1B2$$...
extension:   arguments restored          bash receives sk-live-1234
```

## What is masked

Everything the model can see: user and assistant messages, thinking, tool
arguments, tool results, compaction summaries and history loaded from an older
session. The placeholder is `$$[FRIENDLY_]HASH$$` where `HASH` is 12 characters
of `sha256(key + secret)`; the same secret always gets the same placeholder.

Rules come from:

| Source | Scope |
| --- | --- |
| `<cwd>/.pig/secrets.yml` / `.json` | this project |
| `~/.pig/secrets.yml` / `.json` | every session |
| environment variables whose name matches `KEY`, `SECRET`, `TOKEN`, `PASSWORD`, `PASS`, `AUTH`, `CREDENTIAL`, `PRIVATE`, `OAUTH` | all sessions |
| built-in shapes: GitHub, GitLab, OpenAI, Anthropic tokens | always |

```yaml
# ~/.pig/secrets.yml
- type: plain
  content: sk-live-1234567890
  friendlyName: OPENAI_API_KEY
- type: regex
  content: /company_[A-Za-z0-9]{32}/
  flags: g
  friendlyName: CompanyToken
```

Values shorter than 8 characters are left alone; `mode: replace` entries are
skipped. While the rules run, every placeholder already in the text — and every
one produced by an earlier rule — is hidden behind an opaque sentinel, so a later
rule (say a `[A-Z0-9]{12}` shape) cannot rewrite the hash inside it. The key is random 32 bytes in `~/.pig/state/secret-placeholder.key`
(`0600`, created by the relay on first use, read by the extension).

## The mapping lives in memory

The extension keeps `placeholder -> secret` in its own process and never writes
it to disk. That is what makes the placeholder a one-way token: reading the key
file does not recover a secret.

The mapping is not dropped when the one-second rule cache expires: a tool call
arrives after a full model turn, so only a different key invalidates it. Literal
rules are also seeded into the mapping at load time, so their placeholders
resolve even when the extension never saw the secret (an older relay masked it
before pig, or the message only carries a placeholder).

After a pig restart the mapping is rebuilt from the transcript, which stores the
original text, and from those seeded literal rules; old placeholders keep
working as long as the secret is still in the transcript or in a `plain` rule.
Placeholders in the app's display stay stable because they are derived from the
key and the secret.

The relay separately masks the same values in everything it sends to the app, so
transcripts, screenshots, notifications and the exported diagnostic log are
clean even for an old session whose messages were stored in plaintext.

## Limits

The model has a shell. If it deliberately reads `~/.pig/secrets.yml`, an old
session JSONL (which stores the original text) or the shell's environment, it
sees the value. This protects normal conversations, transcripts, screenshots and
logs; it is not a sandbox.

Set `PIG_RELAY_MASK_SECRETS=0` to turn the app-side masking off.
