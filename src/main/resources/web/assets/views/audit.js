// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

import { t } from "../i18n.js";
import { icon } from "../icons.js";
import { badge, dateTime, el, emptyState, infoBar, segmented, shortId } from "../ui.js";

function typeBadge(type) {
  const variant = type === "COMMAND" ? "info" : type === "OPERATION" ? "ok" : "muted";
  return badge(variant, t(`audit.type.${type}`));
}

function eventRow(item) {
  let summary = "";
  if (item.type === "COMMAND") {
    summary = item.input || "";
  } else if (item.type === "OPERATION") {
    const parts = [item.kind];
    if (item.taskId) parts.push(`#${shortId(item.taskId)}`);
    if (item.resultType) parts.push(t(`tasks.result.${item.resultType}`));
    summary = parts.join(" · ");
  } else if (item.type === "API_CALL") {
    summary = `${item.integrationId || "—"} -> ${item.method || "—"}`;
  }

  const meta = [
    item.actor ? `${t("tasks.operator")}: ${item.actor}` : null,
    item.timestamp ? dateTime(item.timestamp) : null,
  ].filter(Boolean).join("  ·  ");

  return el("div", { class: "list-item" },
    el("div", { class: "task-body" },
      el("div", { class: "task-title" },
        typeBadge(item.type),
        el("span", { class: "mono", text: summary || "—" })),
      meta ? el("div", { class: "task-meta", text: meta }) : null));
}

export async function auditView(ctx) {
  const view = el("div", { class: "view-inner" });
  let filterType = "ALL";
  let filterText = "";
  let auditCfg = { command: true, operation: true, apiCall: false };

  try {
    const payload = await ctx.api.get("/api/v1/audit");
    ctx.state.auditSupported = Boolean(payload?.supported);
    ctx.state.audit = payload?.items || [];
    if (payload?.config) auditCfg = payload.config;
  } catch (failure) {
    view.append(infoBar("err", t("error.backend_unavailable"), failure.text ? failure.text() : t("error.generic")));
  }

  if (!ctx.state.auditSupported && (auditCfg.command || auditCfg.operation || auditCfg.apiCall)) {
    view.append(infoBar("info", t("audit.title"), t("audit.unsupported")));
  }

  const search = el("input", {
    class: "input", type: "search", placeholder: t("audit.filterPlaceholder"),
  });
  const listHost = el("div", { class: "card-body" });

  function renderList() {
    listHost.replaceChildren();
    const items = (ctx.state.audit || []).filter((item) => {
      if (filterType !== "ALL" && item.type !== filterType) return false;
      if (!filterText) return true;
      const haystack = [item.actor, item.input, item.kind, item.integrationId, item.method, item.taskId]
        .filter(Boolean).join(" ").toLowerCase();
      return haystack.includes(filterText);
    });
    if (!items.length) {
      listHost.append(emptyState("file", t("audit.empty"), t("audit.emptyHint")));
      return;
    }
    listHost.append(el("div", { class: "list" }, ...items.map(eventRow)));
  }

  search.addEventListener("input", () => {
    filterText = search.value.trim().toLowerCase();
    renderList();
  });

  const typeOptions = [{ value: "ALL", label: t("audit.type.ALL") }];
  if (auditCfg.command) typeOptions.push({ value: "COMMAND", label: t("audit.type.COMMAND") });
  if (auditCfg.operation) typeOptions.push({ value: "OPERATION", label: t("audit.type.OPERATION") });
  if (auditCfg.apiCall) typeOptions.push({ value: "API_CALL", label: t("audit.type.API_CALL") });

  const typeSeg = segmented(typeOptions, filterType, (value) => {
    filterType = value;
    renderList();
  });

  const card = el("div", { class: "card flush" },
    el("div", { class: "card-head" },
      el("h3", { class: "card-title", text: t("audit.title") }),
      el("div", { class: "card-actions" },
        typeSeg,
        el("div", { class: "search" }, icon("search", 14), search),
        el("button", {
          class: "btn icon-only", type: "button", title: t("common.refresh"),
          onclick: () => ctx.rerender(false),
        }, icon("refresh", 15)))),
    listHost);

  ctx.addAuditListener(renderList);
  renderList();
  view.append(card);
  return view;
}
