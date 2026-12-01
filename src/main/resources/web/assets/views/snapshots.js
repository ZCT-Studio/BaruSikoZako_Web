// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

import { t } from "../i18n.js";
import { icon } from "../icons.js";
import {
  badge, bytes, closeOverlay, dateTime, drawer, duration, el, emptyState, infoBar, relative, shortId,
} from "../ui.js";
import { snapshotActions, snapshotDrawer } from "../components.js";

function row(ctx, snapshot) {
  return el("tr", {
    tabindex: "0",
    onclick: () => openDetail(ctx, snapshot),
    onkeydown: (event) => {
      if (event.target !== event.currentTarget) return;
      if (event.key === "Enter" || event.key === " ") {
        event.preventDefault();
        openDetail(ctx, snapshot);
      }
    },
  },
    el("td", { class: "nowrap" },
      el("div", { text: dateTime(snapshot.createdAt) }),
      el("div", { class: "small muted", text: relative(snapshot.createdAt) })),
    el("td", { class: "id", text: shortId(snapshot.id), title: snapshot.id }),
    el("td", { class: "col-hide-sm", text: snapshot.sourceId || "—" }),
    el("td", {},
      badge(snapshot.consistency === "RELAXED" ? "warn" : "ok",
        snapshot.consistency === "RELAXED" ? t("snap.relaxed") : t("snap.strict"))),
    el("td", { class: "num", text: bytes(snapshot.archiveBytes ?? snapshot.logicalBytes) }),
    el("td", { class: "num col-hide-sm", text: duration(snapshot.elapsedMillis) }),
    el("td", {}, el("div", { class: "row-actions" }, snapshotActions(ctx, snapshot, { compact: true }))));
}

export function openDetail(ctx, snapshot) {
  // The drawer header already carries a close button; the footer keeps actions only.
  const footer = el("div", { class: "row tight" },
    snapshotActions(ctx, snapshot),
    el("div", { class: "spacer" }));
  return drawer({
    title: t("snap.detail"),
    subtitle: dateTime(snapshot.createdAt),
    content: snapshotDrawer(ctx, snapshot),
    footer,
  });
}

export async function snapshotsView(ctx) {
  const state = ctx.state.snapshots;
  const loaded = await ctx.ensureSnapshots();
  const view = el("div", { class: "view-inner" });

  if (!loaded.ok) {
    view.append(infoBar("err", t("error.backend_unavailable"), loaded.error));
  }

  const search = el("input", {
    class: "input", type: "search", placeholder: t("snap.searchPlaceholder"),
    value: state.filter,
  });
  search.addEventListener("input", () => {
    state.filter = search.value.trim().toLowerCase();
    renderTable();
  });

  const tableHost = el("div", { class: "table-wrap" });
  const footerHost = el("div", { class: "card-body", style: { borderTop: "1px solid var(--stroke)" } });

  function filtered() {
    const base = !state.filter ? state.items : state.items.filter((snapshot) =>
      snapshot.id.toLowerCase().includes(state.filter)
      || (snapshot.sourceId || "").toLowerCase().includes(state.filter));
    // Newest first: the host returns its own order, the table is chronological.
    return base.slice().sort((left, right) =>
      String(right.createdAt || "").localeCompare(String(left.createdAt || "")));
  }

  function renderTable() {
    tableHost.replaceChildren();
    const items = filtered();
    if (!state.items.length) {
      tableHost.append(emptyState("database", t("snap.empty"), t("snap.emptyHint")));
    } else if (!items.length) {
      tableHost.append(emptyState("search", t("snap.none"), t("snap.filtered")));
    } else {
      const body = el("tbody");
      for (const snapshot of items) body.append(row(ctx, snapshot));
      tableHost.append(el("table", { class: "table" },
        el("thead", {}, el("tr", {},
          el("th", { text: t("snap.time") }),
          el("th", { text: t("snap.id") }),
          el("th", { class: "col-hide-sm", text: t("snap.source") }),
          el("th", { text: t("snap.consistency") }),
          el("th", { class: "num", text: t("snap.size") }),
          el("th", { class: "num col-hide-sm", text: t("snap.elapsed") }),
          el("th", { class: "num", text: t("snap.actions") }))),
        body));
    }
    footerHost.replaceChildren();
    if (state.next) {
      footerHost.append(el("button", {
        class: "btn", type: "button",
        text: state.loading ? t("common.loading") : t("common.more"),
        disabled: state.loading,
        onclick: async () => {
          const more = await ctx.ensureSnapshots({ more: true });
          if (!more.ok) return;
          renderTable();
        },
      }));
    } else if (state.items.length) {
      footerHost.append(el("span", { class: "small muted", text: `${state.items.length} · ${t("snap.filtered")}` }));
    }
  }

  const repos = ctx.state.status?.repositories || [];
  const repoSelect = repos.length > 1
    ? el("select", {
      class: "select",
      style: { width: "auto", minWidth: "120px" },
      onchange: async (event) => {
        ctx.state.selectedRepo = event.target.value || null;
        await ctx.ensureSnapshots({ reset: true });
        renderTable();
      },
    }, ...repos.map((repo) => el("option", {
      value: repo.id,
      text: repo.displayName && repo.displayName !== repo.id ? `${repo.displayName} (${repo.id})` : repo.id,
      selected: (ctx.state.selectedRepo || repos[0]?.id) === repo.id,
    })))
    : null;

  const card = el("div", { class: "card flush" },
    el("div", { class: "card-head" },
      el("h3", { class: "card-title", text: t("snap.title") }),
      el("div", { class: "card-actions" },
        repoSelect,
        el("div", { class: "search" }, icon("search", 14), search),
        el("button", {
          class: "btn icon-only", type: "button", title: t("common.refresh"),
          onclick: async () => {
            await ctx.ensureSnapshots({ reset: true });
            renderTable();
          },
        }, icon("refresh", 15)))),
    tableHost,
    footerHost);

  // Deletion and completion elsewhere trigger refreshSnapshots; repaint when the
  // freshly loaded list arrives so the table never shows a stale snapshot.
  ctx.addSnapshotListener(() => renderTable());
  renderTable();
  view.append(card);
  return view;
}
