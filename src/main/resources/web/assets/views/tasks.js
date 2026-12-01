// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

import { t } from "../i18n.js";
import { icon } from "../icons.js";
import { el, emptyState, infoBar } from "../ui.js";
import { openResult, taskRow } from "../components.js";

export async function tasksView(ctx) {
  const loaded = await ctx.ensureTasks();
  const view = el("div", { class: "view-inner" });
  if (!loaded.ok) view.append(infoBar("err", t("error.backend_unavailable"), loaded.error));

  const activeHost = el("div", {});
  const historyHost = el("div", {});

  const render = () => {
    const all = ctx.tasksSorted();
    const active = all.filter((task) => task.phase !== "TERMINAL");
    const terminal = all.filter((task) => task.phase === "TERMINAL");

    activeHost.replaceChildren(el("div", { class: "card flush" },
      el("div", { class: "card-head" },
        el("h3", { class: "card-title", text: t("tasks.active") }),
        el("div", { class: "card-actions" },
          el("span", { class: `badge ${ctx.state.streamStatus === "open" ? "ok" : "warn"}` },
            el("span", { class: "dot" }),
            ctx.state.streamStatus === "open" ? t("tasks.live") : t("state.disconnected")))),
      el("div", { class: "card-body" },
        active.length
          ? el("div", { class: "list" }, ...active.map((task) => taskRow(ctx, task, {
            onOpen: (value) => openResult(ctx, value),
            onCancel: () => true,
          })))
          : emptyState("activity", t("tasks.noActive")))));

    historyHost.replaceChildren(el("div", { class: "card flush" },
      el("div", { class: "card-head" },
        el("h3", { class: "card-title", text: t("tasks.history") }),
        el("div", { class: "card-actions" },
          el("button", {
            class: "btn small ghost", type: "button", title: t("common.refresh"),
            onclick: async () => {
              await ctx.ensureTasks({ reset: true });
              render();
            },
          }, icon("refresh", 14)))),
      el("div", { class: "card-body" },
        terminal.length
          ? el("div", { class: "list" }, ...terminal.map((task) => taskRow(ctx, task, {
            onOpen: (value) => openResult(ctx, value),
          })))
          : emptyState("file", t("tasks.noHistory"))),
      ctx.state.tasksNext
        ? el("div", { class: "card-body", style: { borderTop: "1px solid var(--stroke)" } },
          el("button", {
            class: "btn", type: "button", text: t("common.more"),
            onclick: async () => {
              await ctx.ensureTasks({ more: true });
              render();
            },
          }))
        : null));
  };

  ctx.addTaskListener(render);
  render();
  view.append(activeHost, historyHost);
  return view;
}
