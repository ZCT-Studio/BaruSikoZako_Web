// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

import { t } from "../i18n.js";
import { icon } from "../icons.js";
import { badge, dateTime, dialog, duration, el, field, infoBar, segmented, statTile, toast } from "../ui.js";
import { capabilityChips, openResult, taskRow } from "../components.js";

function openBroadcastDialog(ctx) {
  let target = "PLAYERS";
  const input = el("textarea", {
    class: "textarea", rows: "3", maxlength: "256",
    placeholder: t("dash.broadcastPlaceholder"),
  });
  const targetSeg = segmented([
    { value: "PLAYERS", label: t("dash.broadcastPlayers") },
    { value: "ADMINS", label: t("dash.broadcastAdmins") },
  ], target, (value) => { target = value; });

  dialog({
    title: t("dash.broadcast"),
    content: el("div", { style: { display: "flex", flexDirection: "column", gap: "12px" } },
      targetSeg,
      field(t("dash.broadcast"), input)),
    actions: [
      { label: t("common.cancel") },
      {
        label: t("dash.broadcastSend"),
        kind: "primary",
        onClick: async () => {
          const message = input.value.trim();
          if (!message) {
            input.classList.add("invalid");
            input.focus();
            return false;
          }
          try {
            await ctx.api.post("/api/v1/messages", { target, message });
            toast("ok", t("dash.broadcastSent"));
            return true;
          } catch (failure) {
            toast("err", failure.text ? failure.text() : t("error.generic"));
            return false;
          }
        },
      },
    ],
  });
}

export async function dashboardView(ctx) {
  const loaded = await ctx.ensureStatus();
  const status = ctx.state.status;
  const view = el("div", { class: "view-inner" });

  if (!loaded.ok) {
    view.append(infoBar("err", t("error.backend_unavailable"), loaded.error, el("div", { class: "row" },
      el("button", {
        class: "btn small", type: "button", text: t("common.retry"),
        onclick: () => ctx.rerender(true),
      }))));
  }

  const service = status?.status;
  const captureOk = service?.captureAvailable === true;
  const hostVersion = status?.version?.modVersion;
  const backendId = service?.backend;
  const backendInfo = backendId ? status?.mods?.[backendId] : null;
  // Falls back to the loader identifier when the host does not publish display names.
  const backendLabel = backendInfo?.name || backendId || t("common.none");
  const backendVersion = backendInfo?.version || (backendId ? status?.version?.backends?.[backendId] : null);

  const hero = el("div", { class: "card hero" },
    el("div", { class: "hero-icon" }, icon("layers", 26)),
    el("div", { class: "hero-main", style: { minWidth: "0" } },
      el("h2", { text: hostVersion ? `BaruSikoZako ${hostVersion}` : "BaruSikoZako" }),
      // Display name first, loader identifier as small print underneath.
      backendId && backendLabel !== backendId
        ? el("p", { class: "row tight", style: { alignItems: "baseline" } },
          el("span", { class: "small muted", text: backendId }))
        : null,
      el("div", { class: "row tight", style: { marginTop: "8px" } },
        badge(captureOk ? "ok" : "warn", captureOk ? t("dash.captureAvailable") : t("dash.captureUnavailable")),
        backendVersion ? badge("muted", `v${backendVersion}`) : null)),
    el("div", { class: "spacer" }),
    el("div", { class: "row tight hero-actions" },
      ctx.state.session?.role === "admin"
        ? el("button", {
          class: "btn", type: "button", title: t("dash.broadcast"),
          onclick: () => openBroadcastDialog(ctx),
        }, icon("info", 15), t("dash.broadcast"))
        : null,
      el("button", {
        class: "btn icon-only", type: "button", title: t("common.refresh"),
        onclick: () => ctx.rerender(true),
      }, icon("refresh", 15)),
      el("button", {
        class: "btn primary", type: "button",
        onclick: () => ctx.go("create"),
      }, icon("plus", 15), t("create.submit"))));

  const activeWorkers = status?.server?.activeWorkers ?? 0;
  const poolSize = status?.server?.poolSize;
  const workerProgress = poolSize > 0 ? Math.round((activeWorkers / poolSize) * 100) : null;

  const statsHost = el("div", {});
  const renderStats = () => {
    const game = ctx.state.game;
    const playersValue = game?.available ? String(game.onlinePlayerCount ?? 0) : "—";
    const playersHint = game?.available
      ? `${game.worldLoaded ? t("dash.worldLoaded") : t("dash.worldUnloaded")} · ${game.dedicatedServer ? t("dash.dedicated") : t("dash.integrated")}`
      : t("dash.gameUnavailable");
    statsHost.replaceChildren(el("div", { class: "grid cols-4" },
      statTile(t("dash.players"), playersValue, playersHint, { icon: "user" }),
      statTile(t("dash.backend"), backendLabel,
        [backendId, backendVersion ? `v${backendVersion}` : null].filter(Boolean).join(" · "),
        { icon: "database" }),
      statTile(t("dash.workers"), `${activeWorkers} / ${poolSize ?? "—"}`,
        `${t("dash.sessions")} ${status?.server?.sessions ?? 0}`,
        { icon: "activity", progress: workerProgress }),
      statTile(t("dash.streams"), String(status?.server?.streamClients ?? 0),
        `${t("dash.apiVersion")} ${status?.version?.apiVersion || "—"} · ${ctx.streamStatusText()}`,
        { icon: ctx.state.streamStatus === "open" ? "wifi" : "wifiOff" })));
  };
  ctx.addGameListener(renderStats);
  renderStats();

  const integration = el("div", { class: "card" },
    el("div", { class: "card-head" },
      el("h3", { class: "card-title", text: t("dash.integration") }),
      el("div", { class: "card-actions" }, capabilityChips(status?.capabilities))),
    el("div", { class: "card-body" },
      el("dl", { class: "kv" },
        el("dt", { text: t("dash.repository") }),
        el("dd", { class: "mono", text: service?.repositoryDirectory || service?.repositoryId || "—" }),
        el("dt", { text: t("dash.source") }),
        el("dd", { class: "mono", text: status?.integration?.sourceId || "—" }),
        el("dt", { text: t("dash.restoreTarget") }),
        el("dd", { class: "mono", text: status?.integration?.restoreTargetId || "—" }),
        el("dt", { text: t("dash.schedule") }),
        el("dd", {
          text: service?.scheduleIntervalSeconds > 0
            ? t("dash.scheduleEvery", { value: service.scheduleIntervalSeconds })
            : t("dash.scheduleOff"),
        }),
        el("dt", { text: t("dash.server") }),
        el("dd", { class: "mono", text: status?.server?.origin || "—" }))));

  const tasks = ctx.tasksSorted().slice(0, 5);
  const recent = el("div", { class: "card flush" },
    el("div", { class: "card-head" },
      el("h3", { class: "card-title", text: t("dash.recentTasks") }),
      el("div", { class: "card-actions" },
        el("button", {
          class: "btn small ghost", type: "button",
          onclick: () => ctx.go("tasks"),
        }, t("nav.tasks"), icon("arrowRight", 14)))),
    el("div", { class: "card-body" },
      tasks.length
        ? el("div", { class: "list" }, ...tasks.map((task) => taskRow(ctx, task, {
          onOpen: (value) => openResult(ctx, value),
          onCancel: () => true,
        })))
        : el("div", { class: "empty" },
          icon("activity", 28),
          el("span", { text: t("dash.noTasks") }))));

  view.append(hero, statsHost, el("div", { class: "grid cols-2" }, integration, recent));

  const footer = el("div", { class: "row small muted" },
    el("span", { text: `${t("dash.latest")}: ${ctx.state.latestSnapshotAt ? dateTime(ctx.state.latestSnapshotAt) : t("common.never")}` }),
    el("span", { text: "·" }),
    el("span", { text: `${t("system.uiVersion")} ${status?.server?.uiVersion || "—"}` }),
    el("div", { class: "spacer" }),
    el("span", { text: ctx.streamStatusText() }));
  view.append(footer);
  return view;
}

export function latestDuration(ctx) {
  const task = ctx.tasksSorted().find((item) => item.kind === "BACKUP" && item.phase === "TERMINAL");
  return task ? duration(task.elapsedMillis) : null;
}
