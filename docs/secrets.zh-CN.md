**简体中文** · [English](secrets.md)

# 密钥打码

以字面量规则声明的凭据不会进入模型上下文。relay 在 App 发往 pig 的所有内容里把它
替换成稳定占位符，`pigkit/secrets` 扩展在工具执行前把真值放回工具参数。

```
App 输入： "用 sk-live-1234"        → pig 看到： "用 $$OPENAI_API_KEY_A1B2$$"
模型调用： bash curl -H ...$$OPENAI_API_KEY_A1B2$$...
扩展：     还原参数                 → bash 拿到真值
```

模型因此看不到真值，工具仍然可用。

## 哪些打码、打在哪里

| 规则 | App 显示 | 模型上下文 |
| --- | --- | --- |
| `secrets.yml` 的 `type: plain` | 占位符 | 占位符（工具执行前还原） |
| 变量名像凭据的环境变量 | 占位符 | 占位符（工具执行前还原） |
| `secrets.yml` 的 `type: regex` | 占位符 | **真实值** |
| 内置形态（GitHub、GitLab、OpenAI、Anthropic） | 占位符 | **真实值** |

regex 与内置规则只做显示打码。占位符是单向哈希，扩展无法还原自己没见过的值，而
relay 要把值交给扩展，只能落到模型同样能读的文件里。想让模型也看不到某个值，就
把它写成 `secrets.yml` 的 `plain` 条目。

## 规则来源

| 路径 | 作用范围 |
| --- | --- |
| `<cwd>/.pig/secrets.yml` | 当前项目 |
| `~/.pig/secrets.yml` | 所有会话 |
| `<cwd>/.pig/secrets.json` / `~/.pig/secrets.json` | 同上，JSON 格式 |

环境变量在变量名匹配 `KEY`、`SECRET`、`TOKEN`、`PASSWORD`、`PASS`、`AUTH`、
`CREDENTIAL`、`PRIVATE`、`OAUTH` 且值不少于 8 个字符时自动收集。

```yaml
# ~/.pig/secrets.yml
- type: plain
  content: sk-live-1234567890
  friendlyName: OPENAI_API_KEY
```

`friendlyName` 会成为占位符前缀；少于 8 个字符的值不会被替换；`mode: replace`
的条目会被跳过。

## 占位符与 key

`$$[友好名_]HASH$$`，`HASH` 取 `sha256(key + 密钥)` 的 12 个字符：

- 同一个密钥永远得到同一个占位符，跨重启、跨会话一致；
- key 是 32 字节随机值，存在 `~/.pig/state/secret-placeholder.key`（`0600`，
  首次使用时由 relay 创建、扩展读取）。删掉它，下一次 relay 启动会给每个密钥
  生成新的占位符。

relay 会往 pig 的系统提示里追加一段说明，让模型知道占位符是凭据、原样传给工具即可。

设置 `PIG_RELAY_MASK_SECRETS=0` 可以关闭打码。

**限制：** 模型有 shell。如果它主动去读 `~/.pig/secrets.yml`，就能看到明文。这个
机制保护的是对话、会话记录、截图和日志，不是沙箱。
