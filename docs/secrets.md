**English** · [简体中文](secrets.zh-CN.md)

# Secret masking

The relay replaces credentials with a stable placeholder in everything it sends
to the app. Your transcript, screenshots, notifications and the exported
diagnostic log show `$$OPENAI_API_KEY_A1B2C3D4E5F6$$` instead of the key.

**What is and is not protected:** the model still receives the real value. Tools
run inside pig, so a placeholder would reach the tool as a literal string and
every API call would fail. Masking covers the app side — what is displayed,
copied, screenshotted or exported.

## Where rules come from

The relay reads, in this order, every file that exists:

| Path | Scope |
| --- | --- |
| `<cwd>/.pig/secrets.yml` | this project |
| `~/.pig/secrets.yml` | every session |
| `<cwd>/.pig/secrets.json` | same, JSON form |
| `~/.pig/secrets.json` | same, JSON form |

Environment variables whose name looks like a credential
(`KEY`, `SECRET`, `TOKEN`, `PASSWORD`, `PASS`, `AUTH`, `CREDENTIAL`, `PRIVATE`,
`OAUTH`) are collected automatically when the value is at least 8 characters.

Built-in shapes are always masked: GitHub (`gh[opusr]_…`, `github_pat_…`),
GitLab (`glpat-…`), OpenAI (`sk-proj-…`, `sk-…`) and Anthropic (`sk-ant-…`).

## secrets.yml

The entry format matches oh-my-pi:

```yaml
- type: plain
  content: sk-live-1234567890
  friendlyName: OPENAI_API_KEY
- type: regex
  content: /company_[A-Za-z0-9]{32}/
  flags: g
  friendlyName: CompanyToken
```

`type` is `plain` or `regex`; `content` is the literal or a `/pattern/flags`
string; `friendlyName` becomes the placeholder prefix. Entries that set
`mode: replace` are skipped: a fixed replacement would hide which secret a
value was.

Values shorter than 8 characters are never replaced, so ordinary words and
short identifiers are left alone.

## Placeholders

`$$[FRIENDLY_]HASH$$`, where `HASH` is 12 characters derived from
`sha256(key + secret)`:

- the same secret always produces the same placeholder, across restarts and
  sessions;
- the key is random 32 bytes (base64url) in
  `~/.pig/state/secret-placeholder.key`, written `0600` on first use. Without
  it the placeholder cannot be recomputed by someone reading the transcript.

Deleting that file makes every secret produce a different placeholder on the
next relay start; it is safe to delete.

Masking is on by default. Set `PIG_RELAY_MASK_SECRETS=0` to turn it off for the relay process.
