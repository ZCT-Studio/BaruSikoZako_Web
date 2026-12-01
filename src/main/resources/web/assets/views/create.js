// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

import { newIdempotencyKey } from "../api.js";
import { t } from "../i18n.js";
import { icon } from "../icons.js";
import { el, field, infoBar, toast } from "../ui.js";
import { openResult, taskRow } from "../components.js";

const MODES = ["CONFIGURED", "FULL", "INCREMENTAL", "DIFFERENTIAL", "FIXED_CHUNKS", "REBUILD"];

export async function createView(ctx) {
  await ctx.ensureStatus();
  const status = ctx.state.status;
  const view = el("div", { class: "view-inner" });
  let lastTaskId = null;

  const repos = status?.repositories || [];
  const repoSelect = repos.length > 1
    ? el("select", { class: "select" },
      ...repos.map((repo) => el("option", {
        value: repo.id,
        text: repo.displayName && repo.displayName !== repo.id ? `${repo.displayName} (${repo.id})` : repo.id,
        selected: (ctx.state.selectedRepo || repos[0]?.id) === repo.id,
      })))
    : null;

  const mode = el("select", { class: "select" },
    ...MODES.map((value) => el("option", { value, text: t(`create.mode.${value}`) })));
  const note = el("textarea", { class: "textarea", maxlength: "512", rows: "3" });
  const baseline = el("input", { class: "input", placeholder: "00000000-0000-0000-0000-000000000000" });
  const baselineField = field(t("create.baseline"), baseline, t("create.baselineHint"));
  baselineField.classList.add("hidden");

  mode.addEventListener("change", () => {
    const needsBaseline = mode.value === "DIFFERENTIAL" || mode.value === "REBUILD";
    baselineField.classList.toggle("hidden", !needsBaseline);
  });

  const feedback = el("div", {});
  const submit = el("button", { class: "btn primary", type: "submit" },
    icon("play", 14), t("create.submit"));

  const form = el("form", { style: { display: "flex", flexDirection: "column", gap: "14px" } },
    repoSelect ? field(t("snap.repository"), repoSelect) : null,
    field(t("create.mode"), mode),
    field(t("create.note"), note, t("create.noteHint")),
    baselineField,
    feedback,
    el("div", { class: "row" }, submit));

  const progressHost = el("div", {});
  const renderProgress = () => {
    progressHost.replaceChildren();
    if (!lastTaskId) return;
    const task = ctx.state.tasks.get(lastTaskId);
    if (!task) return;
    progressHost.append(el("div", { class: "card flush" },
      el("div", { class: "card-head" },
        el("h3", { class: "card-title", text: t("tasks.title") }),
        el("div", { class: "card-actions" },
          el("button", {
            class: "btn small ghost", type: "button",
            onclick: () => ctx.go("tasks"),
          }, t("nav.tasks"), icon("arrowRight", 14)))),
      el("div", { class: "card-body" }, taskRow(ctx, task, {
        onOpen: (value) => openResult(ctx, value),
        onCancel: () => true,
      }))));
  };
  ctx.addTaskListener(renderProgress);

  form.addEventListener("submit", async (event) => {
    event.preventDefault();
    submit.disabled = true;
    feedback.replaceChildren();
    try {
      const body = {
        mode: mode.value,
        note: note.value.trim() || undefined,
        baseline: (mode.value === "DIFFERENTIAL" || mode.value === "REBUILD") ? baseline.value.trim() : undefined,
        repositoryId: repoSelect ? repoSelect.value : undefined,
      };
      const response = await ctx.api.post("/api/v1/backups", body, { idempotencyKey: newIdempotencyKey() });
      lastTaskId = response?.taskId || null;
      feedback.replaceChildren(infoBar("ok",
        response?.duplicate ? t("create.duplicate") : t("create.accepted"),
        lastTaskId || null));
      toast("ok", t("create.accepted"), lastTaskId ? lastTaskId.slice(0, 8) : null);
      renderProgress();
    } catch (failure) {
      const message = failure.text ? failure.text() : t("error.generic");
      feedback.replaceChildren(infoBar("err", message));
      toast("err", message);
    } finally {
      submit.disabled = false;
    }
  });

  const capabilities = status?.capabilities || {};
  const notice = capabilities.BACKUP === "UNSUPPORTED"
    ? infoBar("warn", t("error.capability_unsupported"))
    : status?.status?.captureAvailable === false
      ? infoBar("warn", t("dash.captureUnavailable"), t("create.busy"))
      : infoBar("info", t("create.title"), t("create.busy"));

  view.append(
    el("div", { class: "card" },
      el("div", { class: "card-head" },
        el("h3", { class: "card-title", text: t("create.title") }),
        el("div", { class: "card-actions" },
          el("span", { class: "mono small muted", text: status?.status?.backend || "" }))),
      el("div", { class: "card-body" }, notice, form)),
    progressHost);
  return view;
}
