**简体中文** · [English](secrets.md)

# 密钥打码

凭据不会进入模型上下文。`pigkit/secrets` 扩展挂在 `context` 事件上——它在每次
请求 provider 之前触发，允许就地修改消息对象——把每个密钥换成稳定占位符。
`tool_call` 在工具执行前把真值放回参数，`tool_result` 把工具回显出来的值重新打码。

```
用户：  "用 sk-live-1234"            模型看到： "用 $$OPENAI_API_KEY_A1B2$$"
模型：  bash curl -H ...$$OPENAI_API_KEY_A1B2$$...
扩展：  还原参数                    bash 拿到 sk-live-1234
```

## 哪些会打码

模型能看到的一切：用户与助手消息、思考内容、工具参数、工具结果、压缩摘要，以及
从旧会话加载的历史。占位符是 `$$[友好名_]HASH$$`，`HASH` 取
`sha256(key + 密钥)` 的 12 个字符；同一个密钥永远得到同一个占位符。

规则来源：

| 来源 | 作用范围 |
| --- | --- |
| `<cwd>/.pig/secrets.yml` / `.json` | 当前项目 |
| `~/.pig/secrets.yml` / `.json` | 所有会话 |
| 变量名匹配 `KEY`、`SECRET`、`TOKEN`、`PASSWORD`、`PASS`、`AUTH`、`CREDENTIAL`、`PRIVATE`、`OAUTH` 的环境变量 | 所有会话 |
| 内置形态：GitHub、GitLab、OpenAI、Anthropic token | 始终 |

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

少于 8 个字符的值不处理；`mode: replace` 的条目会被跳过。规则依次执行时，文本里已有的
占位符、以及前面规则刚生成的占位符，都会先换成不透明哨兵，后面规则（比如
`[A-Z0-9]{12}` 这类形态）就不会改写占位符里的 hash。key 是 32 字节随机值，
存在 `~/.pig/state/secret-placeholder.key`（`0600`，relay 首次使用时创建，扩展读取）。

## 映射只在内存里

扩展把 `占位符 -> 密钥` 保存在自己的进程内，从不落盘。因此占位符是单向的：读到
key 文件也无法还原出密钥。

一秒的规则缓存过期不会清空映射：工具调用总是在一整轮模型输出之后才到，只有 key
变了才会让映射失效。加载时还会把 literal 规则预置进映射，所以即使扩展从没见过真值
（旧 relay 在 pig 之前就遮掉了，或消息里只有占位符），也能反查。

pig 重启后，映射会从会话记录（里面是原文）和预置的 literal 规则重建；只要真值还在
记录里、或写在 `plain` 规则里，旧占位符就继续可用。App 显示用的占位符仍然稳定，
因为它由 key 与密钥派生。

relay 另外会在发往 App 的所有内容里做同样的打码，所以即使是旧会话（消息以明文
存储），会话记录、截图、通知和导出的诊断日志也是干净的。

## 限制

模型有 shell。如果它主动去读 `~/.pig/secrets.yml`、旧会话的 JSONL（里面是原文）
或 shell 的环境变量，就能看到真值。这个机制保护的是正常对话、会话记录、截图和
日志，不是沙箱。

设置 `PIG_RELAY_MASK_SECRETS=0` 可以关闭 App 侧打码。
