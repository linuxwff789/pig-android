// PiG 0.9.5 extension view demo: a week planner panel + dialog.
// Install by copying to ~/.pig/agent/extensions/ and restart pig/relay
// (or run with: pig -e examples/extension-views/view-week.js).
const DAYS = ["周一", "周二", "周三", "周四", "周五", "周六", "周日"];
const REMINDERS = ["不提醒", "5 分钟", "15 分钟", "1 小时"];

export default function viewWeek(pi) {
  const today = new Date();
  const todayIndex = (today.getDay() + 6) % 7;
  const monday = new Date(today);
  monday.setDate(today.getDate() - todayIndex);
  const board = {
    "周一": ["09:30 站会"],
    "周三": ["14:00 评审"],
    "周五": ["16:00 总结"],
  };
  let selectedIndex = todayIndex;
  let reminder = "15 分钟";
  let panel = null;
  let dialog = null;

  const dayDate = (index) => {
    const date = new Date(monday);
    date.setDate(monday.getDate() + index);
    return `${date.getMonth() + 1}/${date.getDate()}`;
  };

  const selectedDay = () => DAYS[selectedIndex];

  const panelContent = () => {
    const day = selectedDay();
    const plans = board[day] || [];
    const cells = DAYS.map((name, index) => {
      const cellPlans = board[name] || [];
      const cell = { value: name, label: dayDate(index) };
      if (index === todayIndex) cell.mark = "current";
      if (index >= 5) cell.dim = true;
      if (cellPlans.length > 0) {
        cell.chips = [{
          text: cellPlans[0],
          color: index === selectedIndex ? "#3366ff" : "accent",
        }];
        if (cellPlans.length > 1) cell.more = cellPlans.length - 1;
      }
      return cell;
    });

    return {
      title: "周计划",
      view: {
        root: {
          kind: "vstack",
          gap: 1,
          children: [
            {
              kind: "markdown",
              text: `### 周计划\n当前选择：**${day}（${dayDate(selectedIndex)}）** · 提醒：${reminder}`,
            },
            {
              kind: "grid",
              id: "week",
              columns: 7,
              head: ["一", "二", "三", "四", "五", "六", "日"],
              selected: day,
              chipRows: 2,
              cells,
            },
            { kind: "dynamic-border" },
            {
              kind: "lines",
              content: plans.length > 0
                ? plans.map((plan, index) => `${index + 1}. ${plan}`)
                : ["（这一天还没有安排）"],
            },
            {
              kind: "vstack",
              gap: 0,
              children: [
                {
                  kind: "mouse-region",
                  id: "open-plan",
                  region: { types: ["press"] },
                  children: [{ kind: "text", text: "打开安排弹窗", paddingX: 0, paddingY: 0 }],
                },
                {
                  kind: "mouse-region",
                  id: "clear-day",
                  region: { types: ["press"] },
                  children: [{ kind: "text", text: "清空当前日", paddingX: 0, paddingY: 0 }],
                },
              ],
            },
          ],
        },
      },
      intents: [
        {
          name: "view-week.pick",
          nodeKey: "week",
          arg: { type: "object", properties: { value: { type: "string" } }, required: ["value"] },
        },
        { name: "view-week.open", nodeKey: "open-plan", arg: { type: "object" } },
        { name: "view-week.clear-day", nodeKey: "clear-day", arg: { type: "object" } },
      ],
    };
  };

  const dialogContent = () => ({
    title: "添加安排",
    view: {
      root: {
        kind: "vstack",
        gap: 1,
        children: [
          {
            kind: "markdown",
            text: `为 **${selectedDay()}（${dayDate(selectedIndex)}）** 添加一条安排`,
          },
          {
            kind: "input",
            id: "plan-input",
            value: "",
            placeholder: "例如：15:00 项目评审",
          },
          {
            kind: "settings-list",
            id: "reminder",
            items: [{
              id: "remind",
              label: "提前提醒",
              currentValue: reminder,
              values: REMINDERS,
            }],
          },
          {
            kind: "text",
            text: "在输入框点「发送」保存；点「关闭」或返回键取消。",
            paddingX: 0,
            paddingY: 0,
          },
        ],
      },
    },
    intents: [
      {
        name: "view-week.add",
        nodeKey: "plan-input",
        arg: { type: "object", properties: { value: { type: "string" } }, required: ["value"] },
      },
      {
        name: "view-week.remind",
        nodeKey: "reminder",
        arg: {
          type: "object",
          properties: { item: { type: "string" }, value: { type: "string" } },
          required: ["item", "value"],
        },
      },
      { name: "view-week.cancel", arg: { type: "object" }, dismiss: true },
    ],
  });

  const refreshPanel = async (ctx) => {
    if (panel) panel = (await ctx.ui.updateView(panel, panelContent())).mount;
  };

  const removeDialog = async (ctx) => {
    if (!dialog) return;
    const old = dialog;
    dialog = null;
    await ctx.ui.removeView(old);
  };

  const show = async (abilities, ctx) => {
    if (!abilities || panel) return;
    if (!abilities.slots.includes("panel") || !abilities.slots.includes("dialog")) return;
    if (!abilities.nodes.includes("grid")) return;
    panel = (await ctx.ui.mountView({ key: "week", slot: "panel", ...panelContent() })).mount;
  };

  pi.onViewAbilities((abilities, ctx) => show(abilities, ctx));
  pi.on("session_start", (_event, ctx) => show(ctx.ui.viewAbilities(), ctx));

  pi.onViewIntent(async (inv, ctx) => {
    const arg = inv.arg || {};
    switch (inv.intent) {
      case "view-week.pick": {
        const index = DAYS.indexOf(arg.value);
        if (index < 0) return { outcome: "refused", error: "未知日期" };
        selectedIndex = index;
        await refreshPanel(ctx);
        return { outcome: "done", answer: { day: selectedDay() } };
      }
      case "view-week.open": {
        if (dialog) await removeDialog(ctx);
        dialog = (await ctx.ui.mountView({
          key: "plan-dialog",
          slot: "dialog",
          ...dialogContent(),
        })).mount;
        return { outcome: "done" };
      }
      case "view-week.clear-day": {
        const removed = (board[selectedDay()] || []).length;
        board[selectedDay()] = [];
        await refreshPanel(ctx);
        return { outcome: "done", answer: { removed } };
      }
      case "view-week.add": {
        const text = String(arg.value || "").trim();
        if (!text) return { outcome: "refused", error: "请输入安排内容" };
        const day = selectedDay();
        if (!Array.isArray(board[day])) board[day] = [];
        board[day].push(text);
        await removeDialog(ctx);
        await refreshPanel(ctx);
        return { outcome: "done", answer: { day, text, reminder } };
      }
      case "view-week.remind": {
        if (arg.item !== "remind" || !REMINDERS.includes(arg.value)) {
          return { outcome: "refused", error: "未知提醒选项" };
        }
        reminder = arg.value;
        if (dialog) dialog = (await ctx.ui.updateView(dialog, dialogContent())).mount;
        await refreshPanel(ctx);
        return { outcome: "done", answer: { reminder } };
      }
      case "view-week.cancel": {
        await removeDialog(ctx);
        return { outcome: "done" };
      }
      default:
        return { outcome: "refused", error: `unknown intent ${inv.intent}` };
    }
  });
}
