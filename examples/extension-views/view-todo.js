// PiG 0.9.5 extension view demo: an interactive todo panel.
// Install by copying to ~/.pig/agent/extensions/ and restart pig/relay
// (or run with: pig -e examples/extension-views/view-todo.js).
const ICON_B64 = "iVBORw0KGgoAAAANSUhEUgAAAEAAAABACAIAAAAlC+aJAAASw0lEQVR42u3a125C62Ku4VxGDvZxzkLvvYMB03u5FhBFFIEtGwRYthFFFLnIBlFEEdzIey+J1lCkKNGaK2Qe7b01h54L+F7p/4fGwfinf/4///L/tH/6K+CvgL8C/r8L+NcCogLiApIC0gKyAvICigLKAqoCaoGmgLaAroC+gKGAsYCpgLmApYC1gK2AvYCjgLOAS+Au4ClwV8BbwFfAX+C+QKBAsECoQLhApEC0QKxAXJAokCyQKpAukCmQLZArkC9wW0ARURFxEUkRaRFZEXkRRRFlEVURtUBTRFtEV0RfxFDEWMRUxFzEUsRaxFbEXsRRxFnEJXAX8RS5K+It4iviL3JfJFAkWCRUJFwkUiRaJFYkLkgUSRZJFUkXyRTJFskVyRdvDCghKiEuISkhLSErIS+hKKEsoSqhFmhKaEvoSuhLGEoYS5hKmEtYSlhL2ErYSzhKOEu4BO4SnhJ3JbwlfCX8Je5LBEoES4RKhEtESkRLxErEBYkSyRKpEukSmRLZErkS+dKNAWVEZcRlJGWkZWRl5GUUZZRlVGXUAk0ZbRldGX0ZQxljGVMZcxlLGWsZWxl7GUcZZxmXwF3GU+aujLeMr4y/zH2ZQJlgmVCZcJlImWiZWJm4IFEmWSZVJl0mUyZbJlcmX74xoIKogriCpIK0gqyCvIKigrKCqoJaoKmgraCroK9gqGCsYKpgrmCpYK1gq2Cv4KjgrOASuCt4KtxV8FbwVfBXuK8QqBCsEKoQrhCpEK0QqxAXJCokK6QqpCtkKmQr5CrkKzcGVBFVEVeRVJFWkVWRV1FUUVZRVVELNFW0VXRV9FUMVYxVTFXMVSxVrFVsVexVHFWcVVwCdxVPlbsq3iq+Kv4q91UCVYJVQlXCVSJVolViVeKCRJVklVSVdJVMlWyVXJV89caAGqIa4hqSGtIashryGooayhqqGmqBpoa2hq6GvoahhrGGqYa5hqWGtYathr2Go4azhkvgruGpcVfDW8NXw1/jvkagRrBGqEa4RqRGtEasRlyQqJGskaqRrpGpka2Rq5Gv3RhQR1RHXEdSR1pHVkdeR1FHWUdVRy3Q1NHW0dXR1zHUMdYx1THXsdSx1rHVsddx1HHWcQncdTx17up46/jq+Ovc1wnUCdYJ1QnXidSJ1onViQsSdZJ1UnXSdTJ1snVydfL1GwMaiBqIG0gaSBvIGsgbKBooG6gaqAWaBtoGugb6BoYGxgamBuYGlgbWBrYG9gaOBs4GLoG7gafBXQNvA18Df4P7BoEGwQahBuEGkQbRBrEGcUGiQbJBqkG6QaZBtkGuQb5xY0ATURNxE0kTaRNZE3kTRRNlE1UTtUDTRNtE10TfxNDE2MTUxNzE0sTaxNbE3sTRxNnEJXA38TS5a+Jt4mvib3LfJNAk2CTUJNwk0iTaJNYkLkg0STZJNUk3yTTJNsk1yTdvDGghaiFuIWkhbSFrIW+haKFsoWqhFmhaaFvoWuhbGFoYW5hamFtYWlhb2FrYWzhaOFu4BO4WnhZ3LbwtfC38Le5bBFoEW4RahFtEWkRbxFrEBYkWyRapFukWmRbZFrkW+daNAW1EbcRtJG2kbWRt5G0UbZRtVG3UAk0bbRtdG30bQxtjG1MbcxtLG2sbWxt7G0cbZxuXwN3G0+aujbeNr42/zX2bQJtgm1CbcJtIm2ibWJu4INEm2SbVJt0m0ybbJtcm374x4AHRA+IHJA9IH5A9IH9A8YDyAdUDaoHmAe0Dugf0DxgeMD5gesD8gOUB6wO2B+wPOB5wPvBv//sn/kDigeQDqQfSD2QeyD6QeyD/cGPAI6JHxI9IHpE+IntE/ojiEeUjqkfUAs0j2kd0j+gfMTxifMT0iPkRyyPWR2yP2B9xPOJ8/FMBjyQeST6SeiT9SOaR7CO5R/KPNwY8IXpC/ITkCekTsifkTyieUD6hekIt0DyhfUL3hP4JwxPGJ0xPmJ+wPGF9wvaE/QnHE86nPxXwROKJ5BOpJ9JPZJ7IPpF7Iv90Y8AzomfEz0iekT4je0b+jOIZ5TOqZ9QCzTPaZ3TP6J8xPGN8xvSM+RnLM9ZnbM/Yn3E843z+UwHPJJ5JPpN6Jv1M5pnsM7ln8s83BnQQdRB3kHSQdpB1kHdQdFB2UHVQCzQdtB10HfQdDB2MHUwdzB0sHawdbB3sHRwdnB1cAncHT4e7Dt4Ovg7+DvcdAh2CHUIdwh0iHaIdYh3igkSHZIdUh3SHTIdsh1yHfOfGgC6iLuIuki7SLrIu8i6KLsouqi5qgaaLtouui76LoYuxi6mLuYuli7WLrYu9i6OLs4tL4O7i6XLXxdvF18Xf5b5LoEuwS6hLuEukS7RLrEtckOiS7JLqku6S6ZLtkuuS794Y0EPUQ9xD0kPaQ9ZD3kPRQ9lD1UMt0PTQ9tD10Pcw9DD2MPUw97D0sPaw9bD3cPRw9nAJ3D08Pe56eHv4evh73PcI9Aj2CPUI94j0iPaI9YgLEj2SPVI90j0yPbI9cj3yvRsD+oj6iPtI+kj7yPrI+yj6KPuo+qgFmj7aPro++j6GPsY+pj7mPpY+1j62PvY+jj7OPi6Bu4+nz10fbx9fH3+f+z6BPsE+oT7hPpE+0T6x/t/uTLxPok+yT6pPuk+mT7ZPrk++f2PAANEA8QDJAOkA2QD5AMUA5QDVALVAM0A7QDdAP8AwwDjANMA8wDLAOsA2wD7AMcA5wCVwD/AMuBvgHeAb4B9wPyAwIDggNCA8IDIgOviPGx8fkBiQHJAakB6QGZAdkBuQH9wY8ILoBfELkhekL8hekL+geEH5guoFtUDzgvYF3Qv6FwwvGF8wvWB+wfKC9QXbC/YXHC84X/7UW+iFxAvJF1IvpF/IvJB9IfdC/uXGgFdEr4hfkbwifUX2ivwVxSvKV1SvqAWaV7Sv6F7Rv2J4xfiK6RXzK5ZXrK/YXrG/4njF+fqnAl5JvJJ8JfVK+pXMK9lXcq/kX28MeEP0hvgNyRvSN2RvyN9QvKF8Q/WGWqB5Q/uG7g39G4Y3jG+Y3jC/YXnD+obtDfsbjjecb38q4I3EG8k3Um+k38i8kX0j90b+7caAd0TviN+RvCN9R/aO/B3FO8p3VO+oBZp3tO/o3tG/Y3jH+I7pHfM7lnes79jesb/jeMf5/qcC3km8k3wn9U76ncw72Xdy7+TfbwwYIhoiHiIZIh0iGyIfohiiHKIaohZohmiH6IbohxiGGIeYhpiHWIZYh9iG2Ic4hjiHuATuIZ4hd0O8Q3xD/MN/FBYfkhiSHJIakh6SGZIdkhuSH94YMEI0QjxCMkI6QjZCPkIxQjlCNUIt0IzQjtCN0I8wjDCOMI0wj7CMsI6wjbCPcIxwjnAJ3CM8I+5GeEf4Rn+4PjYiLkiMSI5IjUiPyIzIjsiNyI9uDBgjGiMeIxkjHSMbIx+jGKMcoxqjFmjGaMfoxujHGMYYx5jGmMdYxljH2MbYxzjGOMe4BO4xnjF3Y7zjP1wfHRMbExckxiTHpMakx2TGZMfkxuTHNwZMEE0QT5BMkE6QTZBPUExQTlBNUAs0E7QTdBP0EwwTjBNME8wTLBOsE2wT7BMcE5wTXAL3BM/kHx2byITohNiEuCAxITkhNSE9ITMhOyE3IT+5MWCKaIp4imSKdIpsinyKYopyimr6txHqKZop2im6KfophinGKaYp5imWKdYptin2KY4pzikugXv6h+tDU8JTIlOiU2JT4oLElOSU1JT0lMyU7JTclPz0xoAZohniGZIZ0hmyGfIZihnKGarZf+zQzNDO0M3QzzDMMM4wzTDPsMywzrDNsM9wzHDOcAn+aH1wRmhGeEZkRnRGbEZckJiRnJGakZ6RmZGdkZuRn90YMEc0RzxHMkc6RzZHPkcxRzlHNf/PKdo5ujn6OYY5xjmmOeY5ljnWObY59jmOOc75Pzo2gTnBOaE54TmROdE5sTlxQWJOck5qTnpOZk52Tm5Ofn5jwALRAvECyQLpAtkC+QLFAuUC1eK/DNIt0C8wLDAuMC0wL7AssC6wLbAvcCz+cL1/wf2CwILggtCC8ILIguiC2IK4ILEguSC1IL0gsyC7ILcgv7gxYIloiXiJZIl0iWyJfIliiXKJavnfN+mXGJYYl5iWmJdYlliX2JbYl3+43rfEv+R+SWBJcEloSXhJZEl0SWxJXJBYklySWpJeklmSXZJbkl/eGPCB6APxB5IPpB/IPpB/oPhA+YHq4+/MMnxg/MD0gfkDywfWj390bLwf+D7wf3D/QeCD4AehD8IfRD6IfhD7IC5IfJD8IPVB+oPMB9kPch/kP24M+ET0ifgTySfST2SfyD9RfKL8RPX598cZPzF9Yv7E8vmH6z2f3H3i/cT3if+T+08CnwQ/CX0S/iTySfST2CdxQeKT5CepT9KfZD7JfpL7JP95Y8AXoi/EX0i+kH4h+0L+heIL5ReqL9Rff3+i6Qvz1x+ud3/h+eLuC+8Xvi/8X9x/Efgi+EXoi/AXkS+iX8S+iAsSXyS/SH2R/iLzRfaL3Bf5rxsDvhF9I/5G8o30G9k38m8U3yi/UX2jFvyvPs5c37i/8Xxz9433G983/m/uvwl8E/wm9E34m8g30W9i38QFiW+S36S+SX+T+Sb7Te6b/PeNAT+IfhD/IPlB+oPsB/kPih+UP6h+UAs0Pzc1OH9wCdw/eH64+8H7g+8H/w/3PwR+CP4Q+iH8Q+SH6A+xH+KCxA/JH1I/pH/I/JD9IfdD/ufGgF9Ev4h/kfwi/UX2i/wXxS/KX1S/qAWaX7S//0OD4xfnLy6B+xfPL3e/eH/x/eL/5f6XwC/BX0K/hH+J/BL9JfZLXJD4JflL6pf0L5lfsr/kfsn/3hiwQrRCvEKyQrpCtkK+QrFCuUK1Qi3QrNCu0K3+sMG+wrHCucIlcK/wrLhb4V3hW+Ffcb8isCK4IrQivCKyIroitiIuSKxIrkitSK/IrMiuyK3Ir24MWCNaI14jWSNdI1sjX6NYo1yjWqMWaNZo1+jW6Nf/vcG6xrbGvsaxxrnGJXCv8ay5W+Nd41vjX3O/JrAmuCa0Jrwmsia6JrYmLkisSa5JrUmvyazJrsmtya9vDNgg2iDeINkg3SDbIN+g2KDcoNqgFmg2aDfoNug3GDb/2WDZYN1g22Df4Njg3OASuDd4Ntxt8G7wbfBvuN8Q2BDcENoQ3hDZEN0Q2xAXJDYkN6Q2pDdkNmQ35DbkNzcGbBFtEW+RbJFukW2Rb1FsUW5RbVELNFu0W3Rb9FsMW4zbvzWYt1i2WLfYtti3OLY4t7gE7i2eLXdbvFt8W/xb7rcEtgS3hLaEt0S2RLfEtsQFiS3JLakt6S2ZLdktuS357Y0BO0Q7xDskO6Q7ZDvkOxQ7lDtUO9QCzQ7tDt0O/Q7DDuMO0w7zDssO6w7bDvsOxw7nDpfAvcOz426Hd4dvh3/H/Y7AjuCO0I7wjsiO6I7YjrggsSO5I7UjvSOzI7sjtyO/uzFgj2iPeI9kj3SPbI98j2KPco9qj1qg2aPdo9uj32PYY9xj2mPeY9lj3WPbY9/j2OPc4xK493j23O3x7vHt8e+53xPYE9wT2hPeE9kT3RPbExck9iT3pPak92T2ZPfk9uT3NwYcEB0QH5AckB6QHZAfUBxQHlAdUAs0B7QHdAf0BwwHjAdMB8wHLAesB2wH7AccB5wHXAL3Ac+BuwPeA74D/gP3BwIHggdCB8IHIgeiB2IH4oLEgeSB1IH0gcyB7IHcgfzhxoAjoiPiI5Ij0iOyI/IjiiPKI6ojaoHmiPaI7oj+iOGI8YjpiPmI5Yj1iO2I/YjjiPOIS+A+4jlyd8R7xHfEf+T+SOBI8EjoSPhI5Ej0SOxIXJA4kjySOpI+kjmSPZI7kj/eGHBCdEJ8QnJCekJ2Qn5CcUJ5QnVCLdCc0J7QndCfMJwwnjCdMJ+wnLCesJ2wn3CccJ5wCdwnPCfuTnhP+E74T9yfCJwIngidCJ+InIieiJ2ICxInkidSJ9InMieyJ3In8qcbA86IzojPSM5Iz8jOyM8ozijPqM6oBZoz2jO6M/ozhjPGM6Yz5jOWM9YztjP2M44zzjMugfuM58zdGe8Z3xn/mfszgTPBM6Ez4TORM9EzsTNxQeJM8kzqTPpM5kz2TO5M/nxjwAXRBfEFyQXpBdkF+QXFBeUF1QW1QHNBe0F3QX/BcMF4wXTBfMFywXrBdsF+wXHBecElcF/wXLi74L3gu+C/cH8hcCF4IXQhfCFyIXohdiEuSFxIXkhdSF/IXMheyF3IX24MuCK6Ir4iuSK9Irsiv6K4oryiuqIWaK5or+iu6K8YrhivmK6Yr1iuWK/YrtivOK44r7gE7iueK3dXvFd8V/xX7q8ErgSvhK6Er0SuRK/ErsQFiSvJK6kr6SuZK9kruSv5K3/9tfhXwF8BfwX83+bfAXvH98lLh3n8AAAAAElFTkSuQmCC";
const ICON_REF = "4c204f3321da8689846b52c8d688b88f6002ab94cc507d853fe2424a77978147";

export default function viewTodo(pi) {
  let mount = null;
  let nextId = 100;
  let filter = "全部";
  let items = [
    { id: "i1", text: "体验扩展视图面板", done: false },
    { id: "i2", text: "点击条目切换完成状态", done: false },
    { id: "i3", text: "在输入框添加一条新待办", done: true },
  ];

  const visible = () => items.filter((item) => {
    if (filter === "未完成") return !item.done;
    if (filter === "已完成") return item.done;
    return true;
  });

  const content = () => {
    const pending = items.filter((item) => !item.done).length;
    const shown = visible();
    const listNode = shown.length > 0
      ? {
          kind: "select-list",
          id: "items",
          items: shown.map((item) => ({
            value: item.id,
            label: `${item.done ? "☑" : "☐"} ${item.text}`,
            description: item.done ? "已完成 · 点击恢复" : "点击标记完成",
          })),
          selectedIndex: -1,
          maxVisible: 6,
        }
      : { kind: "text", text: "没有符合条件的待办。", paddingX: 0, paddingY: 0 };

    return {
      title: "待办面板",
      view: {
        root: {
          kind: "vstack",
          gap: 1,
          children: [
            {
              kind: "hstack",
              gap: 1,
              children: [
                {
                  kind: "image",
                  ref: ICON_REF,
                  mimeType: "image/png",
                  maxWidthCells: 8,
                  maxHeightCells: 8,
                  filename: "todo.png",
                  fallbackColor: "surfaceVariant",
                },
                {
                  kind: "markdown",
                  text: `### 待办面板\n**${pending}** 项未完成 · 共 **${items.length}** 项`,
                },
              ],
            },
            {
              kind: "text",
              text: "点条目切换完成；点「筛选」轮换；点「清除已完成」清理。",
              paddingX: 0,
              paddingY: 0,
            },
            listNode,
            {
              kind: "settings-list",
              id: "filter",
              items: [{
                id: "filter",
                label: "筛选",
                currentValue: filter,
                values: ["全部", "未完成", "已完成"],
              }],
            },
            {
              kind: "input",
              id: "new-item",
              value: "",
              placeholder: "输入待办内容，回车/发送添加",
            },
            { kind: "dynamic-border" },
            {
              kind: "mouse-region",
              id: "clear",
              region: { types: ["press"] },
              children: [{ kind: "text", text: "清除已完成", paddingX: 0, paddingY: 0 }],
            },
          ],
        },
        images: [{ ref: ICON_REF, mimeType: "image/png", data: ICON_B64 }],
      },
      intents: [
        {
          name: "view-todo.toggle",
          nodeKey: "items",
          arg: { type: "object", properties: { value: { type: "string" } }, required: ["value"] },
        },
        {
          name: "view-todo.filter",
          nodeKey: "filter",
          arg: {
            type: "object",
            properties: { item: { type: "string" }, value: { type: "string" } },
            required: ["item", "value"],
          },
        },
        {
          name: "view-todo.add",
          nodeKey: "new-item",
          arg: { type: "object", properties: { value: { type: "string" } }, required: ["value"] },
        },
        { name: "view-todo.clear", nodeKey: "clear", arg: { type: "object" } },
        { name: "view-todo.reset", arg: { type: "object" } },
        {
          name: "view-todo.show-all",
          arg: { type: "object", properties: { scope: { type: "string" } }, required: ["scope"] },
        },
        { name: "view-todo.hide", arg: { type: "object" } },
        { name: "view-todo.show", arg: { type: "object" }, whenHidden: true },
      ],
      bindings: [
        { key: "a", intent: "view-todo.show-all", arg: { scope: "all" }, name: "显示全部" },
      ],
    };
  };

  const refresh = async (ctx) => {
    if (!mount) return;
    const status = await ctx.ui.viewState(mount.key);
    if (status && status.state === "hidden") return;
    mount = (await ctx.ui.updateView(mount, content())).mount;
  };

  const show = async (abilities, ctx) => {
    if (!abilities || mount) return;
    if (!abilities.slots.includes("panel")) return;
    if (!abilities.nodes.includes("select-list") || !abilities.nodes.includes("image")) return;
    mount = (await ctx.ui.mountView({ key: "todo", slot: "panel", ...content() })).mount;
  };

  pi.onViewAbilities((abilities, ctx) => show(abilities, ctx));
  pi.on("session_start", (_event, ctx) => show(ctx.ui.viewAbilities(), ctx));

  pi.onViewIntent(async (inv, ctx) => {
    const arg = inv.arg || {};
    switch (inv.intent) {
      case "view-todo.toggle": {
        const item = items.find((entry) => entry.id === arg.value);
        if (!item) return { outcome: "refused", error: "这条待办已不存在" };
        item.done = !item.done;
        await refresh(ctx);
        return { outcome: "done", answer: { done: item.done } };
      }
      case "view-todo.filter": {
        const next = String(arg.value || "");
        if (arg.item !== "filter" || !["全部", "未完成", "已完成"].includes(next)) {
          return { outcome: "refused", error: "未知筛选" };
        }
        filter = next;
        await refresh(ctx);
        return { outcome: "done", answer: { filter } };
      }
      case "view-todo.add": {
        const text = String(arg.value || "").trim();
        if (!text) return { outcome: "refused", error: "请输入待办内容" };
        items.push({ id: `i${nextId++}`, text, done: false });
        await refresh(ctx);
        return { outcome: "done", answer: { id: items[items.length - 1].id } };
      }
      case "view-todo.show-all": {
        if (arg.scope !== "all") return { outcome: "refused", error: "缺少 scope" };
        filter = "全部";
        await refresh(ctx);
        return { outcome: "done" };
      }
      case "view-todo.clear": {
        const before = items.length;
        items = items.filter((entry) => !entry.done);
        if (items.length !== before) await refresh(ctx);
        return { outcome: "done", answer: { removed: before - items.length } };
      }
      case "view-todo.reset": {
        filter = "全部";
        items = [
          { id: "i1", text: "体验扩展视图面板", done: false },
          { id: "i2", text: "点击条目切换完成状态", done: false },
          { id: "i3", text: "在输入框添加一条新待办", done: true },
        ];
        await refresh(ctx);
        return { outcome: "done" };
      }
      case "view-todo.hide": {
        if (mount) mount = (await ctx.ui.hideView(mount)).mount;
        return { outcome: "done" };
      }
      case "view-todo.show": {
        if (mount) mount = (await ctx.ui.showView(mount)).mount;
        return { outcome: "done" };
      }
      default:
        return { outcome: "refused", error: `unknown intent ${inv.intent}` };
    }
  });
}
