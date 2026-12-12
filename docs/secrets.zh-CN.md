**简体中文** · [English](secrets.md)

# 密钥打码

relay 在发往 App 的所有内容里把凭据替换成稳定的占位符。会话记录、截图、通知和
导出的诊断日志里看到的是 `$$OPENAI_API_KEY_A1B2C3D4E5F6$$`，而不是密钥本身。

**保护范围：** 模型仍然收到真实值。工具在 pig 进程内执行，如果给它占位符，工具
拿到的就是一串字面量，API 调用会直接失败。打码保护的是 App 这一侧——显示、复制、
截图、导出。

## 规则来源

以下文件只要存在就会被读取：

| 路径 | 作用范围 |
| --- | --- |
| `<cwd>/.pig/secrets.yml` | 当前项目 |
| `~/.pig/secrets.yml` | 所有会话 |
| `<cwd>/.pig/secrets.json` | 同上，JSON 格式 |
| `~/.pig/secrets.json` | 同上，JSON 格式 |

变量名看起来像凭据（`KEY`、`SECRET`、`TOKEN`、`PASSWORD`、`PASS`、`AUTH`、
`CREDENTIAL`、`PRIVATE`、`OAUTH`）且值不少于 8 个字符的环境变量会自动收集。

内置形态始终会被打码：GitHub（`gh[opusr]_…`、`github_pat_…`）、GitLab
（`glpat-…`）、OpenAI（`sk-proj-…`、`sk-…`）与 Anthropic（`sk-ant-…`）。

## secrets.yml

条目格式与 oh-my-pi 相同：

```yaml
- type: plain
  content: sk-live-1234567890
  friendlyName: OPENAI_API_KEY
- type: regex
  content: /company_[A-Za-z0-9]{32}/
  flags: g
  friendlyName: CompanyToken
```

`type` 为 `plain` 或 `regex`；`content` 是字面量或 `/pattern/flags` 形式；
`friendlyName` 会成为占位符前缀。带 `mode: replace` 的条目会被跳过：固定替换会
让人看不出被替换的是哪个密钥。

少于 8 个字符的值不会被替换，避免把普通单词和短标识符也打码。

## 占位符

`$$[友好名_]HASH$$`，`HASH` 由 `sha256(key + 密钥)` 派生出的 12 个字符：

- 同一个密钥永远得到同一个占位符，跨重启、跨会话一致；
- key 是 32 字节随机值（base64url），首次使用时写到
  `~/.pig/state/secret-placeholder.key`，权限 `0600`。没有它就无法从会话记录
  反推出占位符对应哪个密钥。

删掉该文件后，下一次 relay 启动会给每个密钥生成新的占位符；删除是安全的。

打码默认开启。给 relay 进程设置 `PIG_RELAY_MASK_SECRETS=0` 可以关闭它。
