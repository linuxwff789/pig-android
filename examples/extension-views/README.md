# Extension view demos（PiG 0.9.5）

两个使用 `ui_view` carrier（`pi.mountView` / `onViewIntent`）的 Node 扩展示例：

- `view-todo.js`：待办面板
  - `markdown`、`image`（内联 PNG）、`select-list`（点击切换完成）、
    `settings-list`（筛选）、`input`（添加待办）、`mouse-region`（清除已完成）、
    `dynamic-border`；
  - 演示 `whenHidden`（隐藏后仍可在面板列表重新打开）以及带常量 `arg` 的
    `bindings`（「显示全部」按钮）。
- `view-week.js`：周计划面板 + 对话框
  - `grid`（7 列日历、今日 `mark:"current"`、周末 `dim`、计划 `chips` / `more`）、
    `lines`、`mouse-region`；
  - 点击「打开安排弹窗」在 `dialog` slot 中打开模态视图，包含 `input` 与
    `settings-list`；`dismiss` intent 处理关闭/返回。

安装到本机（需要重启 pig 或在 App 中重新会话/重载）：

```sh
cp examples/extension-views/view-todo.js examples/extension-views/view-week.js \
  ~/.pig/agent/extensions/
```

也可单独用 `pig -e examples/extension-views/view-todo.js` 启动测试。
